package com.lianyu.ai.feature.chat.ui.viewmodel

import android.app.Application

import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.lianyu.ai.common.ApplicationScopeProvider
import com.lianyu.ai.common.ChatConstants

import com.lianyu.ai.common.RolePromptProvider
import com.lianyu.ai.common.SecureLog


import com.lianyu.ai.database.AppDatabase
import com.lianyu.ai.database.model.ApiProvider
import com.lianyu.ai.database.model.ChatMessage
import com.lianyu.ai.database.model.CompanionEntity
import com.lianyu.ai.database.model.MessageType
import com.lianyu.ai.database.repository.ApiConfigRepository
import com.lianyu.ai.database.repository.ChatRepository
import com.lianyu.ai.database.repository.CompanionRepository
import com.lianyu.ai.database.repository.UserRepository
import com.lianyu.ai.feature.chat.data.ChatContextResolver
import com.lianyu.ai.feature.chat.R
import com.lianyu.ai.feature.chat.voice.ChatTtsController
import com.lianyu.ai.feature.chat.voice.VoiceSynthQueue
import com.lianyu.ai.feature.chat.voice.VoiceSynthState
import com.lianyu.ai.feature.chat.voice.VoiceSynthStatus

import com.lianyu.ai.network.tts.ChatTtsConfig
import com.lianyu.ai.network.tts.ChatTtsMode
import com.lianyu.ai.domain.AiServiceProvider
import com.lianyu.ai.domain.AiCompanionInfo
import com.lianyu.ai.domain.AiChatMessage
import com.lianyu.ai.domain.AiMessageType
import com.lianyu.ai.domain.AiResponse
import com.lianyu.ai.domain.LocalModelStatus
import com.lianyu.ai.domain.SummaryProvider
import com.lianyu.ai.domain.SummaryScope
import com.lianyu.ai.domain.LocalModelProvider
import com.lianyu.ai.domain.ServiceRegistry
import com.lianyu.ai.domain.UserProfileProvider
import com.lianyu.ai.network.ChatTypingState
import com.lianyu.ai.network.LocalModelReply
import com.lianyu.ai.network.tts.TtsService
import com.lianyu.ai.network.tts.VoiceAudioStore


import com.lianyu.ai.common.AppSettingsStore
import com.lianyu.ai.common.StickerInfo
import com.lianyu.ai.common.StickerManager
import com.lianyu.ai.common.TimeoutBudgets
import com.lianyu.ai.uicommon.model.ApiProviderInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock



import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

// ViewModel 实例级作用域，用于 API 调用等需要跨越 UI 生命周期的操作
// 在 onCleared() 中取消，避免作用域泄漏
// [P0 FIX] 超时从25s降至15s：原25s导致消息队列严重堵塞，用户连续发消息时延迟指数增长
// 总链路 = pipeline(8s) + AI调用(15s) + 安全检查(6s) ≈ 29s（比原来39s改善26%）
// [M11 FIX] 超时常量集中到 TimeoutBudgets：原散落在文件顶层，修改需跨文件搜索。
// 保留本地常量作为别名引用 TimeoutBudgets，保持调用点可读性。

class ChatViewModel(
    application: Application,
    private val companionId: Long
) : AndroidViewModel(application) {

    // 实例级作用域，用于 API 调用等需要跨越 UI 生命周期的操作
    private val _appExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        ChatDebugLog.log("[ChatVM] applicationApiScope UNCAUGHT: ${throwable.javaClass.simpleName}: ${throwable.message}")
        SecureLog.e("ChatViewModel", "applicationApiScope uncaught exception", throwable)
    }
    private val applicationApiScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + _appExceptionHandler)

    /**
     * [P0 FIX] 应用级后台作用域，生命周期与 Application 一致。
     * AI 请求运行在此作用域中，确保用户退出聊天页面后请求仍能继续完成并写入数据库，
     * 重新进入聊天时即可看到回复。ViewModel 销毁时不会取消此作用域中的任务。
     */
    private val chatBackgroundScope = ApplicationScopeProvider.scope

    private val database = AppDatabase.getDatabase(application)
    
    private val chatRepository = ChatRepository(database.chatMessageDao())
    private val companionRepository = CompanionRepository(database.companionDao())
    private val apiConfigRepository = ApiConfigRepository(database.apiConfigDao())
    private val summaryProvider = ServiceRegistry.getOrThrow(SummaryProvider::class.java)
    private val userRepository = ServiceRegistry.get(UserRepository::class.java)
    private val stickerManager = StickerManager.getInstance(application)
    private val aiService = ServiceRegistry.get(AiServiceProvider::class.java)
        ?: throw IllegalStateException("AiServiceProvider not registered in ServiceRegistry")
    private val ttsService = TtsService.getInstance(application)

    // ── 聊天页语音回复（AI 消息合成为语音气泡）──
    @Volatile
    private var chatTtsConfig: ChatTtsConfig = ChatTtsConfig.fromSharedPreferences(application)
    private val chatTtsController = ChatTtsController(
        ttsService = ttsService,
        configProvider = { chatTtsConfig },
        // 每个角色可以有自己的音色和语速（存在聊天详情设置里），没设置就沿用全局
        voiceOverrideProvider = {
            val s = chatDetailSettingsStore.getSettings(companionId)
            s.voiceSid.takeIf { it >= 0 } to s.voiceSpeed.takeIf { it > 0f }
        }
    )
    private val chatDetailSettingsStore = com.lianyu.ai.feature.chat.data.ChatDetailSettingsStore(application)
    private val appSettingsStore = AppSettingsStore(application)
    // [P1 FIX] 统一解析上下文设置，消除 ViewModel 中的硬编码上下文条数
    private val contextResolver = ChatContextResolver(appSettingsStore, chatRepository)

    /**
     * 全局 AI 模式（AI 页「云端或本地」开关）：true=本地，false=云端。
     * 界面据此显隐「+」（表情包/相册）；回复生成严格跟随这个模式，互不回退。
     */
    val isLocalMode: StateFlow<Boolean> = appSettingsStore.aiModeLocalFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    // ── 领域类型转换辅助 ──
    private fun CompanionEntity.toAiCompanionInfo() = AiCompanionInfo(
        id = id, name = name, personality = personality,
        age = age, backstory = backstory, speakingStyle = speakingStyle,
        systemPrompt = systemPrompt
    )

    private fun ChatMessage.toAiChatMessage() = AiChatMessage(
        isFromUser = isFromUser, content = content, timestamp = timestamp,
        type = when (type) {
            MessageType.IMAGE -> AiMessageType.IMAGE
            else -> AiMessageType.TEXT
        },
        companionId = companionId
    )

    private fun List<ChatMessage>.toAiChatMessages() = map { it.toAiChatMessage() }

    // ── 消息：Room Flow 做最新一页数据源，_olderMessages 做加载的历史 ──
    // 进入时先从 ChatRepository 内存缓存读取初始数据（HomeViewModel 预热），避免 loading
    private val _recentMessages = MutableStateFlow<List<ChatMessage>>(
        chatRepository.getCachedRecent(companionId) ?: emptyList()
    )
    private val _olderMessages = MutableStateFlow<List<ChatMessage>>(emptyList())

    val messages: StateFlow<List<ChatMessage>> = combine(_recentMessages, _olderMessages) { recent, older ->
        // [P1 FIX] UI 消息列表做上限保护，避免长对话时内存无限增长
        contextResolver.capUiMessages(older + recent).first
    // [L3 FIX] Eagerly → WhileSubscribed(5000)：Eagerly 即使无订阅者也启动 16 路 collect，
    // 持续运行耗电。WhileSubscribed 在无订阅者 5s 后停止，省电。
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), chatRepository.getCachedRecent(companionId) ?: emptyList())

    private val _isLoadingMore = MutableStateFlow(false)
    val isLoadingMore: StateFlow<Boolean> = _isLoadingMore.asStateFlow()

    private val _hasMoreMessages = MutableStateFlow(false)
    val hasMoreMessages: StateFlow<Boolean> = _hasMoreMessages.asStateFlow()

    // true when a loadMore returned fewer than ChatConstants.CHAT_LOAD_MORE_SIZE, meaning no older messages
    private var _reachedEnd = false

    private val _userName = MutableStateFlow("我")
    val userName: StateFlow<String> = _userName.asStateFlow()

    private val _userAvatar = MutableStateFlow<String?>(null)
    val userAvatar: StateFlow<String?> = _userAvatar.asStateFlow()

    private val _events = MutableSharedFlow<ChatUiEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<ChatUiEvent> = _events.asSharedFlow()

    /** 聊天页已关闭（onCleared 之后）。后台还在跑的回复失败时，事件没人接收，改为留给下次进来的页面显示。 */
    @Volatile private var cleared = false

    /** 回复流程里的失败提示：页面还在就直接弹；页面已关闭就留着，用户回到聊天页时再弹。 */
    private fun emitReplyError(message: String) {
        if (cleared) ChatReplyRegistry.postError(companionId, message)
        else _events.tryEmit(ChatUiEvent.Error(message))
    }

    /**
     * 补显示"页面关闭期间回复失败"的提示：进来之前留下的、进来之后才失败的都会接上。
     * 等界面开始接收事件后再发，否则会丢。
     */
    private fun observePendingReplyError() {
        viewModelScope.launch {
            ChatReplyRegistry.pendingError(companionId).collect { pending ->
                if (pending == null) return@collect
                val message = ChatReplyRegistry.takeError(companionId) ?: return@collect
                _events.subscriptionCount.first { it > 0 }
                _events.emit(ChatUiEvent.Error(message))
            }
        }
    }

    companion object {
        // ── 本地模式提示词 ──
        /** 本地历史一次最多取多少条消息再按轮分组（够 10 轮，每轮可能有多个气泡）。 */
        private const val LOCAL_HISTORY_FETCH = 100
        /** 本地历史窗口：正常 5 轮（含这次要回复的这一轮），摘要失败时最多放宽到 10 轮。 */
        private const val LOCAL_HISTORY_ROUNDS = 5
        private const val LOCAL_HISTORY_ROUNDS_MAX = 10
        /** 本地提示词里「系统提示词」的字数上限。 */
        private const val LOCAL_SYSTEM_PROMPT_MAX = 2000
        /** 算上下文预算时给回复和指令留的 token 数。 */
        private const val LOCAL_OUTPUT_RESERVE_TOKENS = 700

        // 追问触发判断正则
        private val QUESTION_REGEX = Regex("[?？]|吗|呢|什么|怎么|为什么|多少|哪|谁|几|是不是|有没有|能不能|会不会|要不要|好不好")
    }

    private val _companionData = MutableStateFlow<CompanionEntity?>(null)
    val companionData: StateFlow<CompanionEntity?> = _companionData.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    // 回复进度放在进程级的 ChatReplyRegistry 里，不跟着聊天页走：
    // 退出聊天页再进来，新的 ViewModel 也能看到「这个角色还有回复在生成」，继续显示"对方正在输入…"。
    // 每个 enterLoading() 必须恰好配一个 exitLoading()，exitLoading() 一律只放在 finally 里。
    private fun enterLoading() {
        ChatReplyRegistry.begin(companionId)
    }

    private fun exitLoading() {
        ChatReplyRegistry.end(companionId)
    }

    /** 跟着进程级的回复进度走：本页的 ViewModel 是新建的，后台还在生成的回复也要显示"对方正在输入…"。 */
    private fun observeReplyProgress() {
        viewModelScope.launch {
            ChatReplyRegistry.isBusy(companionId).collect { busy ->
                if (busy) {
                    if (!chatTypingState.isTyping.value) chatTypingState.startTyping()
                    _isLoading.value = true
                } else {
                    chatTypingState.stopTyping()
                    _isLoading.value = false
                }
            }
        }
    }

    private val _isRegenerating = MutableStateFlow(false)
    val isRegenerating: StateFlow<Boolean> = _isRegenerating.asStateFlow()

    // 本地模式：上一轮触发的摘要还没做完时，这条消息要先等它，期间聊天里显示「正在整理摘要…」
    private val _isSummarizing = MutableStateFlow(false)
    val isSummarizing: StateFlow<Boolean> = _isSummarizing.asStateFlow()

    private suspend fun awaitLocalSummary() {
        if (!summaryProvider.localSummaryBusy.value) return
        _isSummarizing.value = true
        try {
            summaryProvider.awaitLocalSummaryIdle()
        } finally {
            _isSummarizing.value = false
        }
    }

    private val _reasoningText = MutableStateFlow("")
    val reasoningText: StateFlow<String> = _reasoningText.asStateFlow()

    private val _isReasoning = MutableStateFlow(false)
    val isReasoning: StateFlow<Boolean> = _isReasoning.asStateFlow()

    private val _availableApis = MutableStateFlow<List<ApiProviderInfo>>(emptyList())
    val availableApis: StateFlow<List<ApiProviderInfo>> = _availableApis.asStateFlow()

    private val _currentApi = MutableStateFlow<ApiProviderInfo?>(null)
    val currentApi: StateFlow<ApiProviderInfo?> = _currentApi.asStateFlow()

    

    // Typing indicator state for this chat
    private val chatTypingState = ChatTypingState()
    val isTyping: StateFlow<Boolean> = chatTypingState.isTyping
    val typingText: StateFlow<String> = chatTypingState.typingText

    private val turnState = ChatTurnState()

    // 背压: Channel 容量上限 = 100，满时拒绝新消息（不排队，不阻塞）
    private val messageQueue = Channel<String>(capacity = 100)
    private val _queueDepth = MutableStateFlow(0)
    

    

    

    init {
        loadCompanionData()
        loadAvailableApis()
        observeMessages()
        observeReplyProgress()
        observePendingReplyError()
        loadUserProfile()
        startMessageConsumer()
    }

// [P0 FIX] 批量合并窗口：用户快速连发的多条消息在窗口期内合并为一批
// [L4 FIX] 引用 TimeoutBudgets 集中常量：原为文件顶层硬编码 2500L
// 窗口时长2.5秒：平衡"响应速度"和"合并更多消息"
// 窗口内轮询间隔：100ms，避免CPU忙等待
// 单批次最大消息数：防止恶意/异常连续发送导致token溢出

    private fun startMessageConsumer() {
        ChatDebugLog.log("[ChatVM] startMessageConsumer called, companionId=$companionId")
        // 消费者跑在应用级作用域：退出聊天页不会把它取消，队列里已经发出、还没回复的消息照样会被回复。
        // 退出时 onCleared 只关闭队列，消费者把队列里剩下的批次处理完就自己结束。
        chatBackgroundScope.launch(_appExceptionHandler) {
            ChatDebugLog.log("[ChatVM] consumer coroutine STARTED (batch-merge mode)")
            try {
                val batch = mutableListOf<String>()

                while (true) {
                    // 阻塞等待第一条消息（无消息时挂起，不占CPU）
                    val first = messageQueue.receiveCatching()
                    if (first.isClosed) {
                        ChatDebugLog.log("[ChatVM] consumer: channel closed, exiting")
                        break
                    }
                    if (first.exceptionOrNull() != null) continue

                    batch.add(first.getOrThrow())
                    _queueDepth.value = maxOf(0, _queueDepth.value - 1)
                    ChatDebugLog.log("[ChatVM] consumer received first msg of batch: '${batch.last().take(30)}'")

                    // ── 批量合并窗口 ──
                    // 在窗口期内持续收集新消息（不阻塞AI处理，只收集入队消息）
                    val windowStart = System.currentTimeMillis()
                    while (System.currentTimeMillis() - windowStart < TimeoutBudgets.CHAT_VM_BATCH_WINDOW_MS) {
                        val next = messageQueue.tryReceive()
                        if (next.isClosed) {
                            ChatDebugLog.log("[ChatVM] consumer: channel closed during batch window")
                            break
                        }
                        if (next.isFailure) {
                            delay(ChatConstants.MESSAGE_BATCH_POLL_INTERVAL_MS)
                            continue
                        }
                        batch.add(next.getOrThrow())
                        _queueDepth.value = maxOf(0, _queueDepth.value - 1)
                        ChatDebugLog.log("[ChatVM] consumer collected into batch (${batch.size} total): '${batch.last().take(30)}'")
                    }

                    // 窗口结束后再排空一次残余（边界情况：delay期间刚好到达的消息）
                    while (true) {
                        val extra = messageQueue.tryReceive()
                        if (extra.isClosed || extra.isFailure) break
                        batch.add(extra.getOrThrow())
                        _queueDepth.value = maxOf(0, _queueDepth.value - 1)
                    }

                    if (batch.isEmpty()) continue

                    // [P0 FIX] 批次大小安全保护：超限时自动拆分（不丢弃任何消息）
                    // 单批次最多10条消息，超出部分作为下一批次处理
                    val batches = if (batch.size <= ChatConstants.MESSAGE_BATCH_MAX_SIZE) {
                        listOf(batch.toList())
                    } else {
                        ChatDebugLog.log("[ChatVM] Batch overflow: ${batch.size} > ${ChatConstants.MESSAGE_BATCH_MAX_SIZE}, splitting into chunks")
                        batch.chunked(ChatConstants.MESSAGE_BATCH_MAX_SIZE)
                    }

                    for ((batchIndex, subBatch) in batches.withIndex()) {
                        // 第一个子批次开始时，取消上一批次的未完成AI请求
                        if (batchIndex == 0) {
                            val previousJob = turnState.sendMessageJob
                            if (previousJob != null && previousJob.isActive) {
                                ChatDebugLog.log("[ChatVM] Cancelling previous batch AI job before new batch")
                                previousJob.cancel("New message batch started, cancelling stale batch")
                            }
                        } else {
                            // 拆分后的子批次之间短暂间隔，避免API限流
                            delay(300L)
                            // 取消上一子批次的未完成请求
                            val prevSubJob = turnState.sendMessageJob
                            if (prevSubJob?.isActive == true) {
                                prevSubJob.cancel("New message batch started, cancelling stale batch")
                            }
                        }
                        ChatDebugLog.log("[ChatVM] processing sub-batch ${batchIndex + 1}/${batches.size}: ${subBatch.size} messages")

                        try {
                            doSendMessage(batch = subBatch)
                        } catch (e: Exception) {
                            SecureLog.e("ChatViewModel", "doSendMessage failed for sub-batch ${batchIndex + 1}", e)
                            emitReplyError("消息发送失败: ${e.message?.take(50) ?: "未知错误"}")
                        }
                    }

                    batch.clear()
                }
            } catch (e: CancellationException) {
                ChatDebugLog.log("[ChatVM] consumer coroutine CANCELLED")
                throw e
            } catch (e: Exception) {
                ChatDebugLog.log("[ChatVM] consumer coroutine CRASHED: ${e.javaClass.simpleName}: ${e.message}")
                SecureLog.e("ChatViewModel", "Consumer crashed, restarting...", e)
                // [M2 FIX] 加退避延迟：若为确定性崩溃（如 DB 损坏），立即重启会形成快速崩溃循环，
                // 耗 CPU + 刷日志。对比 observeMessages 有 delay(500)，消费者同样需要退避。
                delay(1000)
                startMessageConsumer()
            }
            ChatDebugLog.log("[ChatVM] consumer coroutine ENDED (channel closed)")
        }
    }

    private fun observeMessages() {
        ChatDebugLog.log("[ChatVM] observeMessages START, companionId=$companionId")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                chatRepository.getMessagesForCompanion(companionId, ChatConstants.CHAT_PAGE_SIZE).collect { recent ->
                    _recentMessages.value = recent
                    _hasMoreMessages.value = recent.size >= ChatConstants.CHAT_PAGE_SIZE && !_reachedEnd
                    ChatDebugLog.log("[ChatVM] Room Flow emit: ${recent.size} recent messages")
                }
            } catch (e: CancellationException) {
                ChatDebugLog.log("[ChatVM] observeMessages CANCELLED (viewModelScope cancelled)")
                throw e
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "observeMessages Flow crashed, restarting...", e)
                ChatDebugLog.log("[ChatVM] observeMessages CRASHED: ${e.javaClass.simpleName}: ${e.message}")
                // 延迟重启，避免快速重试风暴
                delay(500)
                observeMessages()
            }
            ChatDebugLog.log("[ChatVM] observeMessages ENDED normally")
        }
    }

    fun loadMoreHistory() {
        if (_isLoadingMore.value || !_hasMoreMessages.value) return
        _isLoadingMore.value = true
        viewModelScope.launch(Dispatchers.IO) {
            delay(200) // 短暂延迟让加载指示器可见
            try {
                val beforeTimestamp = _olderMessages.value.firstOrNull()?.timestamp
                    ?: _recentMessages.value.firstOrNull()?.timestamp
                    ?: Long.MAX_VALUE
                val older = chatRepository.getMessagesBeforeSync(companionId, beforeTimestamp, ChatConstants.CHAT_LOAD_MORE_SIZE)
                if (older.isNotEmpty()) {
                    _olderMessages.value = older.reversed() + _olderMessages.value
                }
                if (older.size < ChatConstants.CHAT_LOAD_MORE_SIZE) {
                    _reachedEnd = true
                }
                _hasMoreMessages.value = !_reachedEnd
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "loadMoreHistory failed", e)
            } finally {
                _isLoadingMore.value = false
            }
        }
    }

    private var avatarUnsubscribe: (() -> Unit)? = null

    private fun loadUserProfile() {
        val provider = ServiceRegistry.get(UserProfileProvider::class.java)
        _userName.value = provider?.getNickname() ?: "我"
        _userAvatar.value = provider?.getAvatar()
        avatarUnsubscribe = provider?.observeAvatar { avatar ->
            _userAvatar.value = avatar
        }
    }

    private fun loadCompanionData() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                companionRepository.getCompanionByIdFlow(companionId).collect { companion ->
                    _companionData.value = companion
                }
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "loadCompanionData failed", e)
            }
        }
    }

    fun refreshCompanionData() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _companionData.value = companionRepository.getCompanionById(companionId)
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "refreshCompanionData failed", e)
            }
        }
    }

    private fun loadAvailableApis() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                apiConfigRepository.getAllConfiguredConfigs().collect { configs ->
                    val apiInfos = configs.map { config ->
                        val baseInfo = ApiProviderInfo.fromName(config.provider.name)
                        baseInfo.copy(
                            displayName = config.name.ifBlank { baseInfo.displayName },
                            configId = config.id
                        )
                    }

                    val apiInfosList = apiInfos.toList()
                    _availableApis.value = apiInfosList

                    val activeConfig = apiConfigRepository.getActiveEnabledConfig()
                    if (activeConfig != null) {
                        val activeInfo = ApiProviderInfo.fromName(activeConfig.provider.name)
                        _currentApi.value = activeInfo.copy(
                            displayName = activeConfig.name.ifBlank { activeInfo.displayName },
                            configId = activeConfig.id
                        )
                    } else if (_currentApi.value == null || apiInfosList.none { it.configId == _currentApi.value?.configId && it.name == _currentApi.value?.name }) {
                        _currentApi.value = apiInfosList.firstOrNull()
                    }
                }
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "loadAvailableApis failed", e)
            }
        }
    }

    fun switchApi(apiInfo: ApiProviderInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val provider = ApiProvider.valueOf(apiInfo.name)
                val config = apiInfo.configId?.let { apiConfigRepository.getConfigById(it) }
                    ?: apiConfigRepository.getConfigByProvider(provider)
                if (config != null) {
                    apiConfigRepository.disableOtherConfigs(config.id)
                    apiConfigRepository.saveConfig(config.copy(isEnabled = true))
                    _currentApi.value = apiInfo
                    SecureLog.i("ChatViewModel", "Switched API to ${apiInfo.displayName}")
                }
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "switchApi failed", e)
            }
        }
    }

    /** 本地模型是否已启用（已加载）。只在本地模式下用来判断能不能生成。 */
    private suspend fun isLocalModelReady(): Boolean {
        val provider = ServiceRegistry.get(LocalModelProvider::class.java) ?: return false
        return provider.isAvailable()
    }

    /**
     * 按当前全局模式检查能不能生成回复。
     * 能返回 null；不能返回要弹出的提示语——用弹出提示条展示，不存进聊天记录。
     */
    private suspend fun blockedHint(): String? {
        return if (appSettingsStore.getAiModeLocal()) {
            if (isLocalModelReady()) null else "请先在 AI 页选择并启用本地模型"
        } else {
            if (apiConfigRepository.getActiveEnabledConfig() == null) "请先配置并启用可用的API" else null
        }
    }

    /** 本地拼历史时，旧图片消息换成「[图片]」（图片消息的 content 是文件路径，不能直接喂给本地模型）。 */
    private fun ChatMessage.localText(): String =
        if (type == MessageType.IMAGE) "[图片]" else content

    /** 本地模型当前加载的上下文长度（token）；读不到时按 8K 算（AI 页的默认值）。 */
    private fun localContextLength(provider: LocalModelProvider): Int = when (val st = provider.getStatus()) {
        is LocalModelStatus.Loaded -> st.contextLength
        is LocalModelStatus.Generating -> st.contextLength
        else -> 8192
    }

    /**
     * 本地模型回复。提示词 = 角色设定 + 我的信息 + 摘要 + 近 5 轮历史（另有规则、问到时间才注入的时间；
     * 角色扮演模式下再加世界书和状态卡）。
     *
     * 历史按「轮」取：一轮 = 用户这次发的（合并后）消息 + 对方的整段回复，不管拆成几个气泡。
     * 保护：上次摘要失败时，没被摘要覆盖的更早轮次也带上（最多 10 轮）；
     * 上下文长度（如 4K）放不下时，先裁掉最旧的轮次。
     */
    private suspend fun generateWithLocalModel(companion: CompanionEntity): String {
        val localProvider = ServiceRegistry.get(LocalModelProvider::class.java)
            ?: throw Exception(getApplication<Application>().getString(R.string.api_error_generic))

        // 历史自己取一批最近消息（本地不跟随「对话上下文条数」，那是云端的设置），再按轮分组
        val recent = contextResolver.getShortHistoryForAi(companion.id, LOCAL_HISTORY_FETCH)
            .filterNot { !it.isFromUser && it.content.replace("\u200B", "").isBlank() }
            .sortedBy { it.timestamp }
        val lastUserMessage = recent.lastOrNull { it.isFromUser }?.localText() ?: ""
        val innerThoughtEnabled = appSettingsStore.getInnerThoughtEnabled(companion.id)

        val name = companion.name
        val selfProfile = userRepository?.getEffectiveSelfProfile(companion.id)
        val userProfileText = selfProfile?.toPromptText().orEmpty()
        // 用户这一轮问的是"关于用户自己"的事（名字、年龄、身高、性别……）时，把答案直接摆在问题前面。
        // 小模型对放在提示词最前面的资料记不牢；只在真的被问到时才加，免得它没事就背资料（同下面的时间）。
        val askHint = selfProfile?.askHint(recent.takeLastWhile { it.isFromUser }.joinToString("\n") { it.localText() }).orEmpty()
        val summaryContext = summaryProvider.getSummaryContext(SummaryScope.COMPANION, companion.id)

        // 窗口：正常 5 轮（含这次要回复的这一轮）；摘要失败时把没被覆盖的轮次也带上，最多 10 轮
        val uncovered = summaryProvider.getUncoveredTurnCount(SummaryScope.COMPANION, companion.id)
        val windowRounds = (uncovered + 1).coerceIn(LOCAL_HISTORY_ROUNDS, LOCAL_HISTORY_ROUNDS_MAX)
        val roundTexts = splitIntoRounds(recent).takeLast(windowRounds).map { round ->
            round.joinToString("\n") { msg ->
                val role = if (msg.isFromUser) "用户" else name
                "$role：${msg.localText()}"
            }
        }

        // 角色设定读法同云端：填了「系统提示词」就用它（上限 2000 字），否则用性格、说话风格、背景
        val customPrompt = companion.systemPrompt?.trim().orEmpty()
        val personaText = buildString {
            if (customPrompt.isNotBlank()) {
                appendLine("【角色设定】")
                appendLine(customPrompt.take(LOCAL_SYSTEM_PROMPT_MAX))
            } else {
                companion.personality?.trim()?.takeIf { it.isNotBlank() }?.let { appendLine("性格：${it.take(300)}") }
                companion.speakingStyle?.trim()?.takeIf { it.isNotBlank() }?.let { appendLine("说话风格：${it.take(100)}") }
                companion.backstory?.trim()?.takeIf { it.isNotBlank() }?.let { appendLine("背景：${it.take(200)}") }
            }
        }

        // 角色扮演模式：身份、世界书、状态卡和回复规则换成角色扮演的一套
        val roleplay = ServiceRegistry.get(com.lianyu.ai.domain.RoleplayProvider::class.java)
            ?.getPrompt(companionId, name, roundTexts.joinToString("\n") + "\n" + lastUserMessage)
        val systemPrompt = if (roleplay != null) buildString {
            appendLine(roleplay.identityLine)
            append(personaText)
            if (userProfileText.isNotBlank()) appendLine("\n$userProfileText")
            if (summaryContext.isNotBlank()) appendLine("\n$summaryContext")
            if (roleplay.contextText.isNotBlank()) appendLine("\n${roleplay.contextText}")
            appendLine()
            append(roleplay.rulesText)
        } else buildString {
            appendLine(RolePromptProvider.getIdentityLine(name))
            append(personaText)
            if (userProfileText.isNotBlank()) {
                appendLine("\n$userProfileText")
            }
            if (summaryContext.isNotBlank()) {
                appendLine("\n$summaryContext")
            }
            appendLine()
            appendLine("回复规则：")
            appendLine("1. 每次回复1-5句短话，控制在15-50字。")
            appendLine("2. 活人语气，自然口语化，不要AI腔。")
            appendLine("3. 每句话用标点结尾（。！？～）。")
            appendLine("4. 不要重复同样的话。")
            appendLine("5. 先回应用户的消息，不要自说自话。")
            if (innerThoughtEnabled) {
                appendLine("6. 心理活动：每轮回复必须包含至少1处括号内的心理活动描写，用（中文圆括号）包裹内心想法，如（脸红）（有点害羞）（偷偷开心）（心跳好快）。要自然、简短、贴合当前情绪，放在回复开头或中间。禁止用【】或其他括号。")
                appendLine("   示例：用户说\u201c在干嘛\u201d → \u201c（发呆中）在想你怎么还不来找我呀…\u201d")
                appendLine("   示例：用户说\u201c晚安\u201d → \u201c（不舍）晚安呀…明天早点找我哦\u201d")
                appendLine("   示例：用户说\u201c哈哈\u201d → \u201c（被逗笑）笑什么啦，给我讲讲嘛~\u201d")
            } else {
                appendLine("6. 禁止使用任何括号。禁止说教。")
            }
            RolePromptProvider.getLocalModelRoleLines().forEachIndexed { index, line ->
                appendLine("${7 + index}. $line")
            }
            appendLine("${7 + RolePromptProvider.getLocalModelRoleLines().size}. 情绪顺着上下文走，不要突然换情绪。")
            appendLine("\n记住：你不是AI，你是活人。直接回复内容，不要输出思考过程。")
            // 只在用户真的问时间/日期时才注入。小模型会把"当前精确时间"当成要说的内容，
            // 无关问题也回答"今天12:15…"，再被历史放大成复读。
            val askingTime = listOf(
                "几点", "时间", "星期", "周几", "礼拜", "几号", "几月", "日期", "多久", "明天", "昨天", "什么时候"
            ).any { lastUserMessage.contains(it) }
            if (askingTime) {
                appendLine()
                appendLine(com.lianyu.ai.network.AiContextTools.buildCurrentTimeContext())
            }
        }

        // 上下文长度保护：放不下时先裁掉最旧的轮次（至少留最新一轮）。
        // 字数当 token 估（中文最坏约 1 字 1 token），留出回复和指令的空间。
        val budgetChars = (localContextLength(localProvider) - LOCAL_OUTPUT_RESERVE_TOKENS).coerceAtLeast(1024)
        var keepFrom = 0
        var historyChars = roundTexts.sumOf { it.length + 1 }
        while (keepFrom < roundTexts.size - 1 && systemPrompt.length + historyChars > budgetChars) {
            historyChars -= roundTexts[keepFrom].length + 1
            keepFrom++
        }
        if (keepFrom > 0) {
            ChatDebugLog.log("[ChatVM] 本地上下文放不下，裁掉最旧 $keepFrom 轮，剩 ${roundTexts.size - keepFrom} 轮")
        }
        val historyText = roundTexts.drop(keepFrom).joinToString("\n")

        // prompt = 最近若干轮对话记录 + 明确指令，让 GgufLocalModel 拼出来的 user 块里包含完整上下文
        val localPrompt = buildString {
            append(historyText).append('\n')
            if (askHint.isNotBlank()) append(askHint).append('\n')
            append("请以${name}的身份，直接针对用户最后一句话自然地回复，不要重复历史内容。")
        }
        // 临时诊断：查清模型输出异常的原因后删除这一行
        ChatDebugLog.log("[LOCAL-PROMPT] system=\n$systemPrompt\n---user=\n$localPrompt")
        // 小模型偶尔直接输出结束符，或只吐引号；清洗后为空就重试一次，避免用户看到"不说话"
        val reply = LocalModelReply.clean(localProvider.generateResponse(prompt = localPrompt, context = systemPrompt), name)
        return reply.ifBlank { LocalModelReply.clean(localProvider.generateResponse(prompt = localPrompt, context = systemPrompt), name) }
    }

    /**
     * 发送消息（非流式模式）。
     * 如果 AI 正在处理中，消息会排队等待，不丢弃。
     */
    fun sendMessage(content: String) {
        ChatDebugLog.log("[ChatVM] sendMessage called, content='${content.take(30)}', apis=${_availableApis.value.size}")

        // 乐观存储：用户消息立即存库显示，不等AI回复。
        // [H1 FIX] 改为 suspend 等待入库完成后再入队：原异步入库与消费者 doSendMessage
        // 存在竞态——消费者可能在用户消息尚未写库时即读取历史，导致 AI 看不到刚发的消息。
        // 现在用 chatBackgroundScope（应用级）串行执行"存库→入队"，保证顺序，且不阻塞 UI 线程。
        val userMessage = ChatMessage(
            companionId = companionId,
            content = content,
            isFromUser = true,
            timestamp = System.currentTimeMillis()
        )
        // 存库+入队放在应用级作用域：发完马上退出聊天页，这条消息也不会丢在半路。
        chatBackgroundScope.launch(Dispatchers.IO + _appExceptionHandler) {
            chatRepository.sendMessage(userMessage)

            // 按当前模式检查能不能生成：不能就弹提示条（不存进聊天记录），这条消息不入队
            val hint = blockedHint()
            if (hint != null) {
                _events.tryEmit(ChatUiEvent.Error(hint))
                return@launch
            }
            val result = messageQueue.trySend(content)
            ChatDebugLog.log("[ChatVM] trySend result=$result, queueDepth=${_queueDepth.value}")
            if (result.isSuccess) {
                _queueDepth.value += 1
            } else if (result.isClosed) {
                // 极端情况：刚发完就退出了聊天页，这一页的队列已经关闭。消息已存进聊天记录，回来后可以再发一次。
                ChatDebugLog.log("[ChatVM] trySend skipped: queue closed (left the chat page right after sending)")
            } else {
                showToast("→ 入队失败: ${result.exceptionOrNull()?.message ?: "closed"}")
                _events.tryEmit(ChatUiEvent.Error("消息队列已满，请稍后再试"))
                SecureLog.w("ChatViewModel", "Message queue full, dropped: ${content.take(20)}...")
            }
        }
    }

    /**
     * 处理一批消息（批量合并模式）。
     * 窗口期内（2.5秒）的多条消息合并为一次AI调用，不丢弃任何消息。
     * AI会看到所有消息内容并像真人一样综合/逐一回复。
     *
     * @param batch 当前批次的所有消息（按时间顺序，最早在前）
     */
    private suspend fun doSendMessage(batch: List<String>) {
        // 同一个角色的回复一次只做一条（包括退出聊天页再进入后新建的 ViewModel 的流水线）：
        // 上一条回复生成并存库之后，下一条才开始取历史，这样它一定能看到上一条回复。
        ChatReplyRegistry.lockOf(companionId).withLock { doSendMessageLocked(batch) }
    }

    private suspend fun doSendMessageLocked(batch: List<String>) {
        val content = if (batch.size == 1) batch[0] else batch.joinToString("\n")
        ChatDebugLog.log("[ChatVM] doSendMessage ENTER, batchSize=${batch.size}, mergedContent='${content.take(50)}', apis=${_availableApis.value.size}")

        // 排队期间模式或模型状态可能变了，这里再检查一次；
        // 不能生成就弹提示条（用户消息已在 sendMessage 中乐观存库显示），不存进聊天记录
        blockedHint()?.let { hint ->
            emitReplyError(hint)
            return@doSendMessageLocked
        }

        // 本地模式：摘要排队中就先等它做完（超时或失败会放行，不会卡住聊天）；云端摘要在后台并行，不等
        if (appSettingsStore.getAiModeLocal()) awaitLocalSummary()

        // cancel已由消费者端统一处理（新批次开始时取消旧批次的AI Job），此处不再重复cancel

        turnState.reset()
        // [P1 FIX] 使用用户设置的上下文条数，不再写死 50；同时走 contextResolver 的缓存减少重复解密
        val fetchedHistory = contextResolver.getHistoryForAi(companionId)
            .filterNot { !it.isFromUser && it.content.replace("\u200B", "").isBlank() }

        // 上下文一致性校验：确保DB中最后的用户消息与当前批次匹配
        val lastUserMsgInDb = fetchedHistory.lastOrNull { it.isFromUser }?.content
        val batchLastMsg = batch.last()
        if (lastUserMsgInDb != batchLastMsg && batch.size == 1) {
            ChatDebugLog.log("[ChatVM] CONTEXT WARNING: processing '$batchLastMsg' but DB lastUserMsg='$lastUserMsgInDb'")
        }
        if (batch.size > 1) {
            ChatDebugLog.log("[ChatVM] Processing batch of ${batch.size} messages, last='${batchLastMsg.take(30)}', DB lastUser='$lastUserMsgInDb'")
        }

        val chatSettings = chatDetailSettingsStore.getSettings(companionId)
        ChatDebugLog.log("[ChatVM] doSendMessage: starting AI response, historySize=${fetchedHistory.size}, stickerProb=${chatSettings.stickerProbability}")
        // [P0 FIX] AI 请求运行在应用级作用域，避免退出聊天页面后因 ViewModel 销毁而取消。
        turnState.sendMessageJob = chatBackgroundScope.startAiResponse(
            history = fetchedHistory,
            stickerProbability = chatSettings.stickerProbability,
            userContentForSummary = content,  // 批量合并后的完整内容用于记录摘要
            batchMessageCount = batch.size   // 告诉AI这是批量消息（用于prompt优化）
        )
        ChatDebugLog.log("[ChatVM] doSendMessage: AI job started, isActive=${turnState.sendMessageJob?.isActive}, joining...")
        // 串行等待当前批次AI回复完成（超时15s）
        try {
            turnState.sendMessageJob?.join()
            ChatDebugLog.log("[ChatVM] doSendMessage: AI job completed normally")
        } catch (e: CancellationException) {
            // join() 只有在"消费者协程自己被取消"时才会抛出；被 join 的回复任务被取消（重新生成、
            // 发图片打断等），join 是正常返回的。这里不重新抛出，消费者下一次挂起时会再次感知取消，由最外层退出。
            ChatDebugLog.log("[ChatVM] doSendMessage: consumer cancelled while waiting for AI job, returning")
            return@doSendMessageLocked
        }
    }
    /**
     * 公共 AI 响应流程：调用 AI → finalizeResponse → 错误处理
     * @param history 聊天历史
     * @param stickerProbability 表情包概率
     * @param userContentForSummary 用于记录摘要的用户内容
     * @param batchMessageCount 批量消息数量（>1表示多条消息合并处理）
     */
    private fun CoroutineScope.startAiResponse(
        history: List<ChatMessage>,
        stickerProbability: Int,
        userContentForSummary: String,
        batchMessageCount: Int = 1
    ) = launch {
        ChatDebugLog.log("[ChatVM] startAiResponse LAUNCHED, companionId=$companionId, batchMsgCount=$batchMessageCount")
        enterLoading()
        try {
            val companion = _companionData.value
            if (companion == null) {
                SecureLog.e("ChatViewModel", "Companion data not loaded yet for id=$companionId")
                ChatDebugLog.log("[ChatVM] startAiResponse: companion is NULL, storing placeholder")
                val errorMessage = ChatMessage(
                    companionId = companionId,
                    content = "系统正在加载伴侣信息，请稍后再试",
                    isFromUser = false,
                    timestamp = System.currentTimeMillis()
                )
                chatRepository.sendMessage(errorMessage)
                // return@launch 之后 finally 照样会执行 exitLoading()，这里不再手动调用（要恰好配对一次）
                return@launch
            }

            ChatDebugLog.log("[ChatVM] startAiResponse: companion loaded, calling AI service...")
            // 严格跟随全局模式：本地模式只走本地模型，云端模式只走云端 API，互不回退
            val localMode = appSettingsStore.getAiModeLocal()
            val aiResponse = if (localMode) {
                AiResponse(content = runInterruptibleSafe(timeoutMs = TimeoutBudgets.CHAT_VM_LOCAL_MODEL_TIMEOUT_MS) {
                    generateWithLocalModel(companion)
                } ?: throw java.util.concurrent.TimeoutException("Local model timeout"))
            } else {
                val historyForAi = history.toAiChatMessages()
                val companionInfo = companion.toAiCompanionInfo()
                runInterruptibleSafe(timeoutMs = TimeoutBudgets.CHAT_VM_API_TIMEOUT_MS) {
                    aiService.sendMessage(companionInfo, historyForAi, stickerProbability)
                } ?: throw java.util.concurrent.TimeoutException("AI response timeout")
            }

            val aiContent = aiResponse.content
            ChatDebugLog.log("[ChatVM] startAiResponse: AI response received, length=${aiContent.length}, startsWithToast=${aiContent.startsWith("[TOAST]")}")
            if (aiContent.startsWith("[TOAST]")) {
                emitReplyError(aiContent.removePrefix("[TOAST]"))
                // 同上：finally 会执行 exitLoading()
                return@launch
            }

            responseFinalizer.finalizeResponse(
                aiContent = aiContent,
                reasoning = aiResponse.reasoningContent,
                userContentForSummary = userContentForSummary,
                logMessage = if (batchMessageCount > 1) "AI batch response received (${batchMessageCount} msgs)"
                           else "AI response received",
                stickersEnabled = !localMode  // 本地模式不发表情包
            )
        } catch (e: CancellationException) {
            SecureLog.e("ChatViewModel", "API call cancelled", e)
            ChatDebugLog.log("[ChatVM] startAiResponse CANCELLED: reason='${e.message}'")
            // [FIX] 所有取消都给用户反馈，不再静默
            // 即使是"正常批量替换"，新批次的回复可能也会失败，用户需要知道当前请求被取消了
            val cancelReason = e.message ?: ""
            val isExpectedSupersede = cancelReason.contains("batch started") ||
                                      cancelReason.contains("Image message") ||
                                      cancelReason.contains("stale")
            if (!isExpectedSupersede) {
                // 非预期的取消——可能是网络超时或系统级中断
                ChatDebugLog.log("[ChatVM] UNEXPECTED cancellation: $cancelReason")
                emitReplyError("回复被打断，请重试")
            } else {
                // 预期的取消（新批次替换）——新回复马上到来，不存占位消息
                ChatDebugLog.log("[ChatVM] Expected cancellation (batch superseded): $cancelReason")
            }
        } catch (e: Exception) {
            val rawMessage = e.message ?: "发送失败"
            ChatDebugLog.log("[ChatVM] startAiResponse EXCEPTION: ${e.javaClass.simpleName}: $rawMessage")
            if (rawMessage.startsWith("[TOAST]")) {
                emitReplyError(rawMessage.removePrefix("[TOAST]"))
            } else {
                emitReplyError(rawMessage)
            }
            SecureLog.e("ChatViewModel", "AI response failed", e)
        } finally {
            ChatDebugLog.log("[ChatVM] startAiResponse FINALLY: exitLoading")
            exitLoading()
        }
    }

    // [P2-8] 回复落地处理器抽取为独立类 AiResponseFinalizer，主类保留委托存根
    private val responseFinalizer = AiResponseFinalizer(
        companionId = companionId,
        chatRepository = chatRepository,
        summaryProvider = summaryProvider,
        stickerManager = stickerManager,
        chatDetailSettingsStore = chatDetailSettingsStore,
        appSettingsStore = appSettingsStore,
        contextResolver = contextResolver,
        aiService = aiService,
        applicationApiScope = applicationApiScope,
        reasoningText = _reasoningText,
        isReasoning = _isReasoning,
        turnState = turnState,
        chatTtsController = chatTtsController,
        questionRegex = QUESTION_REGEX,
    ).apply {
        // 注入 companionInfoProvider，让 Finalizer 能取到当前 companion 数据用于追问
        companionInfoProvider = { _companionData.value?.toAiCompanionInfo() }
    }

    fun clearChatHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                chatRepository.clearChatHistory(companionId)
                VoiceSynthQueue.discardCompanion(companionId)
                summaryProvider.clear(SummaryScope.COMPANION, companionId)
                _olderMessages.value = emptyList()
                _reachedEnd = false
                SecureLog.i("ChatViewModel", "Chat history cleared for companion=$companionId")
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "clearChatHistory failed", e)
            }
        }
    }

    fun recallMessage(message: ChatMessage) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                VoiceSynthQueue.discard(message.id)
                chatRepository.deleteMessage(message)
                SecureLog.d("ChatViewModel", "消息已撤回: id=${message.id}")
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "recallMessage failed", e)
            }
        }
    }

    /**
     * 重新生成指定AI消息的回复
     *
     * [P0 FIX] regenerate是用户主动触发的操作，cancel+replace语义正确：
     * 用户点击"重新生成"时，期望取消当前处理并立即重新生成。
     * 被取消的回复任务会正常结束，消费者的 join() 随之返回，继续处理下一条。
     * 与自动发送新消息的场景不同，regenerate不需要走messageQueue（用户明确意图）。
     */
    fun regenerateMessage(targetMessage: ChatMessage) {
        turnState.sendMessageJob?.cancel()
        // [P0 FIX] 重新生成也运行在应用级作用域，退出聊天后仍能完成。
        turnState.sendMessageJob = chatBackgroundScope.launch {
            turnState.reset()
            // 先按当前模式检查能不能生成：不能就弹提示条（不存进聊天记录），原消息保持不动
            val hint = blockedHint()
            if (hint != null) {
                _events.tryEmit(ChatUiEvent.Error(hint))
                return@launch
            }
            // 本地模式：摘要排队中就先等它做完（超时或失败会放行）
            if (appSettingsStore.getAiModeLocal()) awaitLocalSummary()
            _isRegenerating.value = true
            try {
                VoiceSynthQueue.discard(targetMessage.id)
                chatRepository.deleteMessage(targetMessage)
                // [P1 FIX] 重生成使用用户设置的上下文条数，不再写死 100
                val allMessages = contextResolver.getHistoryForAi(companionId)
                val companion = _companionData.value
                    ?: throw IllegalStateException("Companion data is null")
                val settings = chatDetailSettingsStore.getSettings(companionId)
                // 重新生成同样严格跟随全局模式
                val localMode = appSettingsStore.getAiModeLocal()
                val aiResponse = if (localMode) {
                    AiResponse(content = runInterruptibleSafe(timeoutMs = TimeoutBudgets.CHAT_VM_LOCAL_MODEL_TIMEOUT_MS) {
                        generateWithLocalModel(companion)
                    } ?: throw java.util.concurrent.TimeoutException("Local model timeout"))
                } else {
                    withTimeoutOrNull(TimeoutBudgets.CHAT_VM_API_TIMEOUT_MS) {
                        aiService.sendMessage(companion.toAiCompanionInfo(), allMessages.toAiChatMessages(), settings.stickerProbability)
                    } ?: throw java.util.concurrent.TimeoutException("AI response timeout")
                }
                if (aiResponse.content.startsWith("[TOAST]")) {
                    _events.tryEmit(ChatUiEvent.Error(aiResponse.content.removePrefix("[TOAST]")))
                    return@launch
                }

                responseFinalizer.finalizeResponse(
                    aiContent = aiResponse.content,
                    reasoning = aiResponse.reasoningContent,
                    userContentForSummary = null,
                    logMessage = "重新生成回复: 删除id=${targetMessage.id}",
                    stickersEnabled = !localMode  // 本地模式不发表情包
                )
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "regenerateMessage failed", e)
            } finally {
                _isRegenerating.value = false
            }
        }
    }

    

    private fun showToast(message: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(getApplication<Application>(), message, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private val _previewingVoice = MutableStateFlow(false)

    /** 聊天详情页"试听"是否正在合成（合成中按钮置灰，避免连点排起一串 Breeze 合成） */
    val previewingVoice: StateFlow<Boolean> = _previewingVoice.asStateFlow()

    /**
     * 聊天详情页"试听"：用指定音色/语速读一句固定的话并播放（null = 用当前生效的设置）。
     * 同一时间只允许一次试听；Breeze 在手机上合成很慢，开始时先提示，失败时显示 Breeze 自己的失败原因。
     */
    fun previewVoice(sid: Int?, speed: Float?) {
        if (!_previewingVoice.compareAndSet(false, true)) return
        val provider = ttsService.getCurrentProvider()
        if (provider == com.lianyu.ai.network.tts.TtsProvider.BREEZE) {
            showToast("正在合成试听…Breeze 在手机上较慢，可能要几十秒，第一次还要先加载模型")
        }
        applicationApiScope.launch {
            try {
                val result = chatTtsController.synthesizeVoiceReply("你好呀，这是我的声音，你觉得好听吗？", sid, speed)
                if (result != null) {
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        com.lianyu.ai.uicommon.component.VoicePlayer.toggle(result.first)
                    }
                } else {
                    val reason = if (provider == com.lianyu.ai.network.tts.TtsProvider.BREEZE) {
                        com.lianyu.ai.network.tts.CrispAsrTtsProvider.lastError
                    } else {
                        com.lianyu.ai.network.tts.SherpaLocalTtsProvider.lastError
                    }
                    showToast("试听失败：${reason ?: "语音引擎未就绪，或合成超时"}")
                }
            } finally {
                _previewingVoice.value = false
            }
        }
    }

    /**
     * 用户编辑 AI 发出的消息：先把文字原地改成功（这条消息仍然算 AI 发的）。
     * 语音回复开着时，改完自动重新合成语音（原来是纯文字的也一样）：旧语音立刻删除，
     * 新语音走全局合成队列，没人在合成就马上开始，否则排队。语音回复没开就只改文字。
     * 排队中/合成中的消息不能编辑（菜单里不显示"编辑"）。
     * 运行在应用级作用域：改完马上退出聊天页，也会把重新合成排进队列。
     */
    fun editAiMessage(message: ChatMessage, newText: String) {
        val text = newText.trim()
        if (text.isEmpty() || message.isFromUser) return
        val status = VoiceSynthState.statusOf(message.id)
        if (status == VoiceSynthStatus.WAITING || status == VoiceSynthStatus.SYNTHESIZING) return
        val wasVoice = message.type == MessageType.VOICE || message.content.startsWith("[语音]")
        chatBackgroundScope.launch {
            try {
                if (wasVoice) {
                    chatRepository.replaceMessageWithText(message.id, text)
                    VoiceAudioStore.delete(message.linkString)
                } else {
                    chatRepository.updateMessageContent(message.id, text)
                }
                // 旧的"对方还在思考"跟着旧语音一起作废
                VoiceSynthState.clear(message.id)
                // 上下文缓存是按"最后一条消息的 id"判断过期的，编辑不会改 id，
                // 必须手动清掉缓存，AI 下一轮才会读到修改后的文字
                contextResolver.clearCache(companionId)
                if (chatTtsController.isVoiceReplyEnabled() && chatTtsController.hasSpeakableText(text)) {
                    VoiceSynthQueue.enqueue(message.id, companionId, text, chatTtsController, chatRepository)
                }
            } catch (e: Exception) {
                SecureLog.w("ChatViewModel", "editAiMessage failed: ${e.message}")
                showToast("修改失败")
            }
        }
    }

    /**
     * 长按"对方还在思考"：重新合成。原语音（如果还有）先删除，消息变回文字，再进合成队列：
     * 没人在合成就马上开始，否则排队。排队中/合成中的不处理。
     */
    fun retryVoice(message: ChatMessage) {
        if (message.isFromUser) return
        val status = VoiceSynthState.statusOf(message.id)
        if (status == VoiceSynthStatus.WAITING || status == VoiceSynthStatus.SYNTHESIZING) return
        val wasVoice = message.type == MessageType.VOICE || message.content.startsWith("[语音]")
        val text = (if (wasVoice) com.lianyu.ai.common.VoiceMessageCodec.extractText(message.content) else message.content)
            ?.trim().orEmpty()
        if (text.isEmpty()) return
        chatBackgroundScope.launch {
            try {
                if (wasVoice) {
                    chatRepository.replaceMessageWithText(message.id, text)
                    VoiceAudioStore.delete(message.linkString)
                }
                if (chatTtsController.hasSpeakableText(text)) {
                    VoiceSynthQueue.enqueue(message.id, companionId, text, chatTtsController, chatRepository)
                } else {
                    VoiceSynthState.clear(message.id)
                }
            } catch (e: Exception) {
                SecureLog.w("ChatViewModel", "retryVoice failed: ${e.message}")
                showToast("重新合成失败")
            }
        }
    }

    /** 长按"准备说……"：停止排队，这条显示"对方还在思考"。已经在合成的不能停。 */
    fun cancelQueuedVoice(message: ChatMessage) {
        VoiceSynthQueue.cancelWaiting(message.id)
    }

    /**
     * 发送表情包消息
     * 使用 fileName 存储以便后续查找显示
     *
     * [P0 FIX] 统一走 messageQueue：无论AI是否在处理中，表情包都通过队列串行处理。
     * 移除了 _isLoading 判断的else分支（原分支直接启动AI Job绕过队列，造成并发竞态）。
     * 队列排空机制确保快速连发时只处理最新一条，不会产生冗余AI调用。
     */
    fun sendSticker(sticker: StickerInfo) {
        val stickerId = sticker.description
            ?: sticker.fileName?.removePrefix("sticker_")?.removeSuffix(".png")?.takeIf { it.isNotBlank() }
            ?: sticker.name
        // [P0 FIX] 始终通过 sendMessage → messageQueue → doSendMessage 的完整流水线
        // 这保证了：安全检查、串行化、队列排空、旧请求取消 等机制全部生效
        sendMessage("[$stickerId]")
    }



    /**
     * 发送图片消息并调用视觉AI模型进行识别
     *
     * [P0 FIX] 图片消息现在会取消正在进行的文本AI请求（如果有的话），
     * 避免视觉Job与队列中的文本Job并发执行导致上下文混乱和回复错乱。
     * 视觉处理独立于messageQueue（因为需要特殊参数），但通过cancel保证互斥。
     */
    fun sendImageMessage(imagePath: String) {
        ChatDebugLog.log("[VISION] sendImageMessage CALLED, imagePath=$imagePath")
        SecureLog.i("VISION", "========== sendImageMessage CALLED ==========")
        SecureLog.i("VISION", "imagePath=$imagePath")
        // [P0 FIX] 取消正在进行的AI请求（可能是队列消费者正在处理的文本消息）
        // 这确保视觉请求不会与过时的文本回复并发，避免"答非所问"
        val previousJob = turnState.sendMessageJob
        if (previousJob != null && previousJob.isActive) {
            ChatDebugLog.log("[VISION] Cancelling previous AI job before vision processing")
            SecureLog.i("VISION", "Cancelling previous AI job before vision processing")
            previousJob.cancel("Image message sent, cancelling previous AI request")
        }
        turnState.reset()
        // [P0 FIX] 视觉请求运行在应用级作用域，退出聊天后仍能完成。
        turnState.sendMessageJob = chatBackgroundScope.launch {
            try {
                ChatDebugLog.log("[VISION] sendImageMessage: Starting coroutine, path=$imagePath")
                SecureLog.i("VISION", "sendImageMessage: Starting coroutine, path=$imagePath")
                enterLoading()

                val userMessage = ChatMessage(
                    companionId = companionId,
                    content = imagePath,
                    isFromUser = true,
                    timestamp = System.currentTimeMillis(),
                    type = MessageType.IMAGE,
                    linkString = imagePath
                )
                chatRepository.sendMessage(userMessage)
                SecureLog.d("ChatViewModel", "Image message sent, path=$imagePath")
                

                // [P1 FIX] 图片理解使用用户设置的上下文条数，不再写死 50
                val history = contextResolver.getHistoryForAi(companionId)
                val companion = _companionData.value
                ChatDebugLog.log("[VISION] companion loaded? ${companion != null}")

                if (companion != null) {
                    val settings = chatDetailSettingsStore.getSettings(companionId)
                    ChatDebugLog.log("[VISION] calling aiService.sendMessageWithImage, timeout=${TimeoutBudgets.CHAT_VM_VISION_TIMEOUT_MS}ms")
                    val aiResponse = withTimeoutOrNull(TimeoutBudgets.CHAT_VM_VISION_TIMEOUT_MS) {
                        aiService.sendMessageWithImage(companion.toAiCompanionInfo(), history.toAiChatMessages(), imagePath, settings.stickerProbability)
                    } ?: run {
                        ChatDebugLog.log("[VISION] TIMEOUT - sendMessageWithImage returned null after ${TimeoutBudgets.CHAT_VM_VISION_TIMEOUT_MS}ms")
                        throw Exception(getApplication<Application>().getString(R.string.api_error_generic))
                    }
                    ChatDebugLog.log("[VISION] aiResponse received, length=${aiResponse.content.length}, content=${aiResponse.content}")

                    // Handle [TOAST] prefix — show as toast, don't store as chat message
                    val aiContent = aiResponse.content
                    if (aiContent.startsWith("[TOAST]")) {
                        val toastMsg = aiContent.removePrefix("[TOAST]")
                        ChatDebugLog.log("[VISION] TOAST branch hit, tryEmit result=${_events.tryEmit(ChatUiEvent.Error(toastMsg))}")
                        SecureLog.w("ChatViewModel", "AI image response is a toast: $toastMsg")
                    } else {
                        ChatDebugLog.log("[VISION] normal reply branch, calling finalizeResponse")
                        responseFinalizer.finalizeResponse(
                            aiContent = aiContent,
                            reasoning = aiResponse.reasoningContent,
                            userContentForSummary = "[图片]",
                            logMessage = "AI image response received"
                        )
                        ChatDebugLog.log("[VISION] finalizeResponse returned")
                    }
                } else {
                    ChatDebugLog.log("[VISION] SKIPPED - companion is null, no AI call made!")
                }
            } catch (e: CancellationException) {
                SecureLog.e("ChatViewModel", "Image API call cancelled", e)
            } catch (e: Exception) {
                ChatDebugLog.log("[VISION] EXCEPTION: ${e.javaClass.simpleName}: ${e.message}")
                SecureLog.e("ChatViewModel", "sendImageMessage failed", e)
                val rawMessage = e.message ?: "发送失败"
                if (rawMessage.startsWith("[TOAST]")) {
                    _events.tryEmit(ChatUiEvent.Error(rawMessage.removePrefix("[TOAST]")))
                } else {
                    _events.tryEmit(ChatUiEvent.Error(rawMessage))
                    // 错误消息仅通过UI事件展示，不存库——避免污染AI历史上下文
                }
            } finally {
                exitLoading()
            }
        }
    }

    /**
     * 发送视频消息（暂不支持视频理解，仅发送标记）
     */
    

    // ── 聊天页 TTS 控制（供 UI 调用）──

    /** 是否开启"语音回复"模式（供 UI/Finalizer 读取，实时读取最新配置） */
    fun isVoiceReplyEnabled(): Boolean = chatTtsConfig.mode == ChatTtsMode.VOICE_BAR

    /** 是否正在用 Breeze 语音回复（人物设置页的"消息合并"开关据此自动打开并锁定） */
    fun isBreezeVoiceReply(): Boolean = chatTtsController.isBreezeVoiceReply()

    

    

    /**
     * 语音条模式（VOICE_BAR）：仅合成音频返回路径，由 UI 写入 ChatMessage.linkString + type=VOICE。
     * 复用现有 VoiceMessageBubble 渲染，无需改 UI。
     */
    

    override fun onCleared() {
        super.onCleared()
        cleared = true
        // 离开聊天后别让语音继续在后台播
        com.lianyu.ai.uicommon.component.VoicePlayer.stop()
        // 只关闭消息队列，不取消消费者：消费者跑在应用级作用域，
        // 会把队列里已经发出、还没回复的消息处理完再自己结束，退出聊天页不会丢回复。
        messageQueue.close()
        // applicationApiScope 只剩"离开就该停"的事（追问、试听等），这里取消。
        // 不要取消 turnState.sendMessageJob：AI 请求在 chatBackgroundScope（应用级作用域），
        // 退出聊天页面后继续运行并写入数据库，重新进入聊天时即可看到回复。
        applicationApiScope.cancel()
        
        avatarUnsubscribe?.invoke()
        avatarUnsubscribe = null
        chatTypingState.stopTyping()
        _isLoading.value = false
        _isRegenerating.value = false
        _reasoningText.value = ""
        _isReasoning.value = false
        _recentMessages.value = emptyList()
        _olderMessages.value = emptyList()
        _reachedEnd = false
        _hasMoreMessages.value = false
        // [P1 FIX] 退出聊天页时清理上下文缓存，避免内存泄漏
        contextResolver.clearCache(companionId)
    }
}

class ChatViewModelFactory(
    private val application: Application,
    private val companionId: Long
) : ViewModelProvider.Factory {
    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
        @Suppress("UNCHECKED_CAST")
        return ChatViewModel(application, companionId) as T
    }
}
