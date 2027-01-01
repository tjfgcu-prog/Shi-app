package com.lianyu.ai.feature.chat.ui.viewmodel

import android.app.Application

import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.lianyu.ai.common.AppLog
import com.lianyu.ai.common.ApplicationScopeProvider
import com.lianyu.ai.common.ChatConstants
import com.lianyu.ai.common.LocalModelQueue

import com.lianyu.ai.common.RolePromptProvider
import com.lianyu.ai.common.SecureLog


import com.lianyu.ai.database.AppDatabase
import com.lianyu.ai.database.model.ApiProvider
import com.lianyu.ai.database.model.ChatMessage
import com.lianyu.ai.database.model.CompanionEntity
import com.lianyu.ai.database.model.MessageType
import com.lianyu.ai.database.repository.ApiConfigRepository
import com.lianyu.ai.database.repository.ChatRepository
import com.lianyu.ai.database.repository.filterDecrypted
import com.lianyu.ai.database.repository.CompanionRepository
import com.lianyu.ai.database.repository.UserRepository
import com.lianyu.ai.feature.chat.data.ChatContextResolver
import com.lianyu.ai.feature.chat.R
import com.lianyu.ai.feature.chat.reply.ReplyQueue
import com.lianyu.ai.feature.chat.voice.ChatTtsController
import com.lianyu.ai.feature.chat.voice.CompanionVoiceOverride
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
import com.lianyu.ai.domain.SummaryRound
import com.lianyu.ai.domain.SummaryScope
import com.lianyu.ai.domain.LocalModelProvider
import com.lianyu.ai.domain.ServiceRegistry
import com.lianyu.ai.domain.UserProfileProvider
import com.lianyu.ai.network.LocalModelReply
import com.lianyu.ai.network.tts.TtsService
import com.lianyu.ai.network.tts.VoiceAudioStore


import com.lianyu.ai.common.AppSettingsStore
import com.lianyu.ai.common.StickerInfo
import com.lianyu.ai.common.StickerManager
import com.lianyu.ai.common.TimeoutBudgets
import com.lianyu.ai.common.VoiceMessageCodec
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

    // 实例级作用域，只给跟页面绑定的任务用（如聊天详情页的试听）；回复相关的都在进程级的 ReplyQueue 里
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
            CompanionVoiceOverride(
                sid = s.voiceSid.takeIf { it >= 0 },
                speed = s.voiceSpeed.takeIf { it > 0f },
                breezeVoiceId = s.breezeVoiceId.takeIf { it.isNotBlank() }
            )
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

    companion object {
        // ── 本地模式提示词 ──
        /** 本地历史一次最多取多少条消息再按轮分组（够 10 轮，每轮可能有多个气泡）。 */
        private const val LOCAL_HISTORY_FETCH = 100

        /** 找"最新一轮""还没摘要的轮次"时往回取多少条消息。 */
        private const val HISTORY_SCAN_FETCH = 300

        private const val BUSY_HINT = "对方正在回复，等回完再试"

        /** 本地历史窗口：正常 5 轮（含这次要回复的这一轮），还没进摘要的轮次多时最多放宽到 10 轮。 */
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

    // 回复状态（正在输入 / 整理摘要 / 重新生成 / 忙）住在进程级的 ReplyQueue 里：
    // 退出再进聊天页时，新页面一订阅就恢复，不会因为页面销毁而丢。
    val replyState: StateFlow<ReplyQueue.LaneState> = ReplyQueue.state(companionId)

    /** 取角色资料。刚进聊天页、资料还没加载完时直接查库，免得队列里等着的回合撞上"还没加载"。 */
    private suspend fun currentCompanion(): CompanionEntity? =
        _companionData.value ?: companionRepository.getCompanionById(companionId)

    private val _reasoningText = MutableStateFlow("")
    val reasoningText: StateFlow<String> = _reasoningText.asStateFlow()

    private val _isReasoning = MutableStateFlow(false)
    val isReasoning: StateFlow<Boolean> = _isReasoning.asStateFlow()

    private val _availableApis = MutableStateFlow<List<ApiProviderInfo>>(emptyList())
    val availableApis: StateFlow<List<ApiProviderInfo>> = _availableApis.asStateFlow()

    private val _currentApi = MutableStateFlow<ApiProviderInfo?>(null)
    val currentApi: StateFlow<ApiProviderInfo?> = _currentApi.asStateFlow()

    

    private val turnState = ChatTurnState()

    init {
        loadCompanionData()
        loadAvailableApis()
        observeMessages()
        loadUserProfile()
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
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "loadCompanionData failed", e)
            }
        }
    }

    fun refreshCompanionData() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _companionData.value = companionRepository.getCompanionById(companionId)
            } catch (e: CancellationException) {
                throw e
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
            } catch (e: CancellationException) {
                throw e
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
     * 能返回 null；不能返回要显示的提示语——在顶栏下方显示一行小字，不存进聊天记录。
     */
    private suspend fun blockedHint(): String? {
        return if (appSettingsStore.getAiModeLocal()) {
            if (isLocalModelReady()) null else "请先在 AI 页选择并启用本地模型"
        } else {
            if (apiConfigRepository.getActiveEnabledConfig() == null) "请先配置并启用可用的API" else null
        }
    }

    /**
     * 本地拼历史时：旧图片消息换成「[图片]」（图片消息的 content 是文件路径，不能直接喂给本地模型）；
     * 语音消息只留原文（content 带时长前缀和控制字符，不去掉模型会照着学）。
     */
    private fun ChatMessage.localText(): String =
        if (type == MessageType.IMAGE) "[图片]" else VoiceMessageCodec.toModelText(content)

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
     * 历史按「轮」取：一轮 = 用户发的消息 + 对方的整段回复，不管拆成几个气泡。
     * 保护：上次摘要失败时，没被摘要覆盖的更早轮次也带上（最多 10 轮）；
     * 上下文长度（如 4K）放不下时，先裁掉最旧的轮次。
     */
    private suspend fun generateWithLocalModel(companion: CompanionEntity): String {
        val localProvider = ServiceRegistry.get(LocalModelProvider::class.java)
            ?: throw Exception(getApplication<Application>().getString(R.string.api_error_generic))

        // 历史自己取一批最近消息（本地不跟随「对话上下文条数」，那是云端的设置），再按轮分组
        val recent = contextResolver.getShortHistoryForAi(companion.id, LOCAL_HISTORY_FETCH)
            .filterNot { !it.isFromUser && it.content.replace("\u200B", "").isBlank() }
        val lastUserMessage = recent.lastOrNull { it.isFromUser }?.localText() ?: ""
        val innerThoughtEnabled = appSettingsStore.getInnerThoughtEnabled(companion.id)

        val name = companion.name
        val selfProfile = userRepository?.getEffectiveSelfProfile(companion.id)
        val userProfileText = selfProfile?.toPromptText().orEmpty()
        val userBriefText = selfProfile?.toBriefText().orEmpty()
        val summaryContext = summaryProvider.getSummaryContext(SummaryScope.COMPANION, companion.id)

        // 窗口：正常 5 轮（含这次要回复的这一轮）；还没进摘要的轮次也带上（第 6 轮时是 6 轮），最多 10 轮
        val coveredUntil = summaryProvider.getCoveredUntil(companion.id)
        val rounds = splitIntoRounds(recent)
        val windowRounds = rounds.count { it.last().timestamp > coveredUntil }
            .coerceIn(LOCAL_HISTORY_ROUNDS, LOCAL_HISTORY_ROUNDS_MAX)
        val roundTexts = rounds.takeLast(windowRounds).map { round ->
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

        // prompt = 最近若干轮对话记录 + 对方的精简信息（小模型更看重末尾，完整信息在系统提示词里）+ 明确指令，
        // 让 GgufLocalModel 拼出来的 user 块里包含完整上下文
        val briefLine = if (userBriefText.isBlank()) "" else "$userBriefText\n"
        val localPrompt = "$historyText\n${briefLine}请以${name}的身份，直接针对用户最后一句话自然地回复，不要重复历史内容。"
        // 临时诊断：查清模型输出异常的原因后删除这一行
        ChatDebugLog.log("[LOCAL-PROMPT] system=\n$systemPrompt\n---user=\n$localPrompt")
        // 小模型偶尔直接输出结束符，或只吐引号；清洗后为空就重试一次，避免用户看到"不说话"
        val reply = LocalModelReply.clean(localProvider.generateResponse(prompt = localPrompt, context = systemPrompt), name)
        return reply.ifBlank { LocalModelReply.clean(localProvider.generateResponse(prompt = localPrompt, context = systemPrompt), name) }
    }

    /**
     * 发送消息（非流式模式）。
     * 用户消息先存库（立即显示），再交给进程级的 ReplyQueue 排队；
     * AI 还在回复时发不出去（不能连发）；发出去的消息退出聊天页也照样会被回复。
     *
     * @return false = AI 还在回复，这条没发出去
     */
    fun sendMessage(content: String): Boolean {
        ChatDebugLog.log("[ChatVM] sendMessage called, content='${content.take(30)}', apis=${_availableApis.value.size}")
        // 先占位：AI 还在回复时不能连发
        if (!reserveReply()) return false

        // 乐观存储：用户消息立即存库显示，不等AI回复。
        // [H1 FIX] 先等入库完成再入队：否则队列可能在用户消息尚未写库时就读取历史，AI 看不到刚发的消息。
        // 运行在应用级作用域：发完马上退出聊天页，存库和入队也会完成。
        val userMessage = ChatMessage(
            companionId = companionId,
            content = content,
            isFromUser = true,
            timestamp = System.currentTimeMillis()
        )
        chatBackgroundScope.launch(Dispatchers.IO) {
            var queued = false
            try {
                val messageId = chatRepository.sendMessage(userMessage)

                // 按当前模式检查能不能生成：不能就显示一行提示（不存进聊天记录），这条消息不入队
                val hint = blockedHint()
                if (hint != null) {
                    notifyProblem(hint)
                    return@launch
                }
                ReplyQueue.submitText(companionId, messageId)
                queued = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "sendMessage failed", e)
                notifyProblem("消息发送失败: ${e.message?.take(50) ?: "未知错误"}")
            } finally {
                if (!queued) ReplyQueue.release(companionId)
            }
        }
        return true
    }

    /** 出问题了：记进实时日志，聊天页开着时显示在顶部。 */
    private fun notifyProblem(message: String) {
        AppLog.diag("提示", message.take(80))  // 截短：错误原文可能很长、带出内容；完整原因另有普通日志
        _events.tryEmit(ChatUiEvent.Error(message))
    }

    /** 占一个回复的位；AI 还在回复时占不到，给一行提示。 */
    private fun reserveReply(): Boolean {
        if (ReplyQueue.reserve(companionId)) return true
        notifyProblem(BUSY_HINT)
        return false
    }

    /** 回复编号为 [messageId] 的用户消息，由 ReplyQueue 调用。 */
    private suspend fun doSendMessage(messageId: Long) {
        ChatDebugLog.log("[ChatVM] doSendMessage ENTER, messageId=$messageId, apis=${_availableApis.value.size}")

        // 发出到现在模式或模型状态可能变了，这里再检查一次；
        // 不能生成就显示一行提示（用户消息已在 sendMessage 中乐观存库显示），不存进聊天记录
        blockedHint()?.let { hint ->
            notifyProblem(hint)
            return@doSendMessage
        }

        turnState.reset()
        val history = contextResolver.getHistoryForAi(companionId)
            .filterNot { !it.isFromUser && it.content.replace("\u200B", "").isBlank() }
        // 这条可能已经随聊天记录一起被清空
        if (history.none { it.id == messageId }) return

        val chatSettings = chatDetailSettingsStore.getSettings(companionId)
        ChatDebugLog.log("[ChatVM] doSendMessage: starting AI response, historySize=${history.size}, stickerProb=${chatSettings.stickerProbability}")
        // 本回合在 ReplyQueue 的协程里直接跑完（同一角色一次只有一个回合）
        runAiResponse(history, chatSettings.stickerProbability)
        summarizeEarlierRounds()
        ChatDebugLog.log("[ChatVM] doSendMessage: AI response finished")
    }

    /**
     * 新的一轮回复完后看看要不要摘要：取聊天记录里还没摘过、且不含当前这一轮的那些轮
     * （按现在的样子，编辑、重新生成、撤回都已经反映在里面），满 5 轮摘要管理器就做。
     * 放在回复之后：本地模型一次只能算一件事，这样当前这条不用多等。
     */
    private suspend fun summarizeEarlierRounds() {
        try {
            val coveredUntil = summaryProvider.getCoveredUntil(companionId)
            val recent = chatRepository.getMessagesAfterSync(companionId, coveredUntil, HISTORY_SCAN_FETCH)
                .filterDecrypted()
            val earlier = splitIntoRounds(recent).dropLast(1)
                .filter { round -> round.any { it.isFromUser } }
            if (earlier.isEmpty()) return
            val rounds = earlier.map { round ->
                val (user, replies) = round.partition { it.isFromUser }
                SummaryRound(user.summaryText(), replies.summaryText())
            }
            val name = currentCompanion()?.name ?: "角色"
            val self = userRepository?.getEffectiveSelfProfile(companionId)
            summaryProvider.summarizeRounds(
                companionId, name, self?.name.orEmpty(), self?.note.orEmpty(),
                rounds, coveredUntil, earlier.last().last().timestamp
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SecureLog.e("ChatViewModel", "Summary failed: ${e.message}", e)
        }
    }

    /** 摘要只看文字：语音气泡取它的原文，图片记为「[图片]」。 */
    private fun List<ChatMessage>.summaryText(): String =
        map { it.localText().replace("\u200B", "").trim() }.filter { it.isNotEmpty() }.joinToString("\n")

    /**
     * 公共 AI 响应流程：调用 AI → finalizeResponse → 错误处理
     * @param history 聊天历史
     * @param stickerProbability 表情包概率
     */
    private suspend fun runAiResponse(history: List<ChatMessage>, stickerProbability: Int) {
        ChatDebugLog.log("[ChatVM] runAiResponse START, companionId=$companionId")
        ReplyQueue.setTyping(companionId, true)
        try {
            val companion = currentCompanion()
            if (companion == null) {
                SecureLog.e("ChatViewModel", "Companion data not loaded yet for id=$companionId")
                ChatDebugLog.log("[ChatVM] runAiResponse: companion is NULL, storing placeholder")
                val errorMessage = ChatMessage(
                    companionId = companionId,
                    content = "系统正在加载伴侣信息，请稍后再试",
                    isFromUser = false,
                    timestamp = System.currentTimeMillis()
                )
                chatRepository.sendMessage(errorMessage)
                return
            }

            ChatDebugLog.log("[ChatVM] runAiResponse: companion loaded, calling AI service...")
            // 严格跟随全局模式：本地模式只走本地模型，云端模式只走云端 API，互不回退
            val localMode = appSettingsStore.getAiModeLocal()
            val aiResponse = if (localMode) {
                AiResponse(content = generateLocalQueued(companion))
            } else {
                val historyForAi = history.toAiChatMessages()
                val companionInfo = companion.toAiCompanionInfo()
                runInterruptibleSafe(timeoutMs = TimeoutBudgets.CHAT_VM_API_TIMEOUT_MS) {
                    aiService.sendMessage(companionInfo, historyForAi, stickerProbability)
                } ?: throw java.util.concurrent.TimeoutException("AI response timeout")
            }

            val aiContent = aiResponse.content
            ChatDebugLog.log("[ChatVM] runAiResponse: AI response received, length=${aiContent.length}, startsWithToast=${aiContent.startsWith("[TOAST]")}")
            if (aiContent.startsWith("[TOAST]")) {
                notifyProblem(aiContent.removePrefix("[TOAST]"))
                return
            }

            responseFinalizer.finalizeResponse(
                aiContent = aiContent,
                reasoning = aiResponse.reasoningContent,
                logMessage = "AI response received",
                stickersEnabled = !localMode  // 本地模式不发表情包
            )
        } catch (e: CancellationException) {
            // 回合不会被新消息打断（回复完才能再发），能走到这里只有应用级作用域被取消
            ChatDebugLog.log("[ChatVM] runAiResponse CANCELLED: reason='${e.message}'")
            throw e
        } catch (e: Exception) {
            val rawMessage = e.message ?: "发送失败"
            ChatDebugLog.log("[ChatVM] runAiResponse EXCEPTION: ${e.javaClass.simpleName}: $rawMessage")
            if (rawMessage.startsWith("[TOAST]")) {
                notifyProblem(rawMessage.removePrefix("[TOAST]"))
            } else {
                notifyProblem(rawMessage)
            }
            SecureLog.e("ChatViewModel", "AI response failed", e)
        } finally {
            ChatDebugLog.log("[ChatVM] runAiResponse FINALLY")
            ReplyQueue.setTyping(companionId, false)
        }
    }

    /**
     * 进本地模型队列生成（摘要优先，其余按先后），排队期间顶部显示"排队中"或"正在整理摘要"。
     * 超时从轮到自己、引擎空出来之后才开始算。
     */
    private suspend fun generateLocalQueued(companion: CompanionEntity): String =
        LocalModelQueue.withTurn(
            LocalModelQueue.Priority.TEXT,
            onQueued = { ReplyQueue.setQueued(companionId, true) },
            onStart = { ReplyQueue.setQueued(companionId, false) }
        ) {
            ServiceRegistry.get(LocalModelProvider::class.java)?.awaitIdle()
            runInterruptibleSafe(timeoutMs = TimeoutBudgets.CHAT_VM_LOCAL_MODEL_TIMEOUT_MS) {
                generateWithLocalModel(companion)
            } ?: throw java.util.concurrent.TimeoutException("Local model timeout")
        }

    // [P2-8] 回复落地处理器抽取为独立类 AiResponseFinalizer，主类保留委托存根
    private val responseFinalizer = AiResponseFinalizer(
        companionId = companionId,
        chatRepository = chatRepository,
        stickerManager = stickerManager,
        chatDetailSettingsStore = chatDetailSettingsStore,
        appSettingsStore = appSettingsStore,
        contextResolver = contextResolver,
        aiService = aiService,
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

    /**
     * 撤回最新一轮：[message] 是这一轮里自己发的那条，它和下面对方的回复一起彻底删掉
     * （语音、图片文件也删），之后不会再进 AI 参考、聊天记录和摘要。更早的轮次不能撤回。
     * 放在应用级作用域里做：撤回后马上退出聊天页也不会被取消。
     */
    fun recallMessage(message: ChatMessage) {
        if (!message.isFromUser || !reserveReply()) return
        chatBackgroundScope.launch(Dispatchers.IO) {
            try {
                ReplyQueue.cancelFollowUp(companionId)
                // 直接读库：解不开密的那几条也要跟着删掉
                val from = chatRepository.getMessagesAfterSync(companionId, message.timestamp - 1, HISTORY_SCAN_FETCH)
                val index = from.indexOfFirst { it.id == message.id }
                if (index < 0 || from.drop(index + 1).any { it.isFromUser }) return@launch
                deleteMessages(from.drop(index))
                SecureLog.d("ChatViewModel", "已撤回最新一轮: id=${message.id}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "recallMessage failed", e)
                notifyProblem("撤回失败")
            } finally {
                ReplyQueue.release(companionId)
            }
        }
    }

    /** 彻底删掉这几条消息：取消语音合成、删记录、删语音和图片文件。 */
    private suspend fun deleteMessages(messages: List<ChatMessage>) {
        messages.forEach {
            VoiceSynthQueue.discard(it.id)
            chatRepository.deleteMessage(it)
            val file = it.linkString
            when {
                file.isNullOrBlank() -> Unit
                it.type == MessageType.VOICE -> VoiceAudioStore.delete(file)
                it.type == MessageType.IMAGE -> java.io.File(file).delete()
                else -> Unit
            }
        }
    }

    /**
     * 重新生成最新一次回复（[targetMessage] 是其中一个气泡）：这次回复的气泡先全部删掉再重新回。
     *
     * 交给进程级的 ReplyQueue 处理，退出聊天页后仍能完成。
     * 文字生成期间打不开菜单，更早的回复也没有"重新生成"；这里再挡一次。
     */
    fun regenerateMessage(targetMessage: ChatMessage) {
        ReplyQueue.submitRegenerate(companionId, targetMessage)
    }

    /**
     * 用户改了自己最新发的那条消息：它下面的回复全部删掉重新生成。没改或改成空的什么都不做。
     * 同样交给 ReplyQueue。
     */
    fun editUserMessage(message: ChatMessage, newText: String) {
        val text = newText.trim()
        if (!message.isFromUser || text.isEmpty() || text == message.content.trim()) return
        if (!ReplyQueue.submitEdit(companionId, message, text)) notifyProblem(BUSY_HINT)
    }

    /** 重试：最新发的那条下面没有回复时（生成失败、中途划掉了 App），让对方重新看这条再回。 */
    fun retryMessage(message: ChatMessage) {
        if (!message.isFromUser) return
        val isImage = message.type == MessageType.IMAGE
        if (isImage && isLocalMode.value) {
            notifyProblem("本地模式不能看图片，切到云端模式再重试")
            return
        }
        if (!reserveReply()) return
        if (isImage) ReplyQueue.submitImage(companionId, message.content)
        else ReplyQueue.submitText(companionId, message.id)
    }

    /** 重新生成的实际流程，由 ReplyQueue 在轮到它时调用。 */
    private suspend fun runRegenerate(targetMessage: ChatMessage) {
        if (!readyToReplace()) return
        val reply = latestReply(chatRepository.getMessagesAfterSync(companionId, 0L, HISTORY_SCAN_FETCH))
        if (reply.none { it.id == targetMessage.id }) return
        replaceReply(reply, logMessage = "重新生成回复: 换掉 ${reply.size} 条", failureHint = "重新生成失败")
    }

    /** 编辑后重新回复的实际流程，由 ReplyQueue 在轮到它时调用。 */
    private suspend fun runEditAndReply(target: ChatMessage, newText: String) {
        if (!readyToReplace()) return
        val recent = chatRepository.getMessagesAfterSync(companionId, 0L, HISTORY_SCAN_FETCH)
        val index = recent.indexOfLast { it.id == target.id }
        // 只能改最新一轮里自己的那条
        if (index < 0 || !recent[index].isFromUser || recent.drop(index + 1).any { it.isFromUser }) return
        val reply = recent.drop(index + 1)
        chatRepository.updateMessageContent(target.id, newText)
        replaceReply(reply, logMessage = "编辑后重新回复: 换掉 ${reply.size} 条", failureHint = "重新回复失败")
    }

    /** 换回复之前：当前模式能不能生成（不能就提示，什么都不改）。 */
    private suspend fun readyToReplace(): Boolean {
        turnState.reset()
        val hint = blockedHint()
        if (hint != null) {
            notifyProblem(hint)
            return false
        }
        return true
    }

    /** 先把 [old] 这次回复彻底删掉，再生成新的。没生成出来就长按自己那条点"重试"。 */
    private suspend fun replaceReply(old: List<ChatMessage>, logMessage: String, failureHint: String) {
        ReplyQueue.setTyping(companionId, true)
        try {
            deleteMessages(old)
            val history = contextResolver.getHistoryForAi(companionId)
                .filterNot { !it.isFromUser && it.content.replace("\u200B", "").isBlank() }
            val companion = currentCompanion()
                ?: throw IllegalStateException("Companion data is null")
            val settings = chatDetailSettingsStore.getSettings(companionId)
            // 同样严格跟随全局模式
            val localMode = appSettingsStore.getAiModeLocal()
            val aiResponse = if (localMode) {
                AiResponse(content = generateLocalQueued(companion))
            } else {
                withTimeoutOrNull(TimeoutBudgets.CHAT_VM_API_TIMEOUT_MS) {
                    aiService.sendMessage(companion.toAiCompanionInfo(), history.toAiChatMessages(), settings.stickerProbability)
                } ?: throw java.util.concurrent.TimeoutException("AI response timeout")
            }
            if (aiResponse.content.startsWith("[TOAST]")) {
                notifyProblem(aiResponse.content.removePrefix("[TOAST]"))
                return
            }
            responseFinalizer.finalizeResponse(
                aiContent = aiResponse.content,
                reasoning = aiResponse.reasoningContent,
                logMessage = logMessage,
                stickersEnabled = !localMode  // 本地模式不发表情包
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SecureLog.e("ChatViewModel", failureHint, e)
            notifyProblem("$failureHint: ${e.message?.removePrefix("[TOAST]")?.take(50) ?: "未知错误"}")
        } finally {
            ReplyQueue.setTyping(companionId, false)
        }
    }

    private val _previewingVoice = MutableStateFlow(false)

    /** 聊天详情页"试听"是否正在合成（合成中按钮置灰，避免连点排起一串 Breeze 合成） */
    val previewingVoice: StateFlow<Boolean> = _previewingVoice.asStateFlow()

    /**
     * 聊天详情页"试听"：用指定音色/语速读一句固定的话并播放（null = 用当前生效的设置）。
     * 同一时间只允许一次试听；Breeze 在手机上合成很慢。开始和失败原因记进实时日志。
     */
    fun previewVoice(sid: Int?, speed: Float?) {
        if (!_previewingVoice.compareAndSet(false, true)) return
        val provider = ttsService.getCurrentProvider()
        if (provider == com.lianyu.ai.network.tts.TtsProvider.BREEZE) {
            AppLog.diag("提示", "正在合成试听…Breeze 在手机上较慢，可能要几十秒，第一次还要先加载模型")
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
                    AppLog.diag("提示", "试听失败：${reason ?: "语音引擎未就绪"}")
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
                // Breeze 没选自添加的音色时只保留文字
                if (chatTtsController.isVoiceReplyEnabled() && chatTtsController.hasSpeakableText(text) &&
                    !chatTtsController.missingVoice()
                ) {
                    VoiceSynthQueue.enqueue(message.id, companionId, text, chatTtsController, chatRepository)
                }
            } catch (e: Exception) {
                SecureLog.w("ChatViewModel", "editAiMessage failed: ${e.message}")
                notifyProblem("修改失败")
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
                if (chatTtsController.missingVoice()) {
                    notifyProblem("没有选定自添加的音色，不能合成")
                    return@launch
                }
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
                notifyProblem("重新合成失败")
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
     * [P0 FIX] 和文字走同一条路：AI 还在回复时发不出去。
     */
    fun sendSticker(sticker: StickerInfo) {
        val stickerId = sticker.description
            ?: sticker.fileName?.removePrefix("sticker_")?.removeSuffix(".png")?.takeIf { it.isNotBlank() }
            ?: sticker.name
        // [P0 FIX] 始终通过 sendMessage → ReplyQueue → doSendMessage 的完整流水线
        // 这保证了：安全检查、串行化 等机制全部生效
        sendMessage("[$stickerId]")
    }



    /**
     * 发送图片消息并调用视觉AI模型进行识别。
     *
     * 图片消息先存库（立即显示），再交给进程级的 ReplyQueue：退出聊天页也会完成。
     * AI 还在回复时发不出去。
     */
    fun sendImageMessage(imagePath: String) {
        ChatDebugLog.log("[VISION] sendImageMessage CALLED, imagePath=$imagePath")
        SecureLog.i("VISION", "========== sendImageMessage CALLED ==========")
        SecureLog.i("VISION", "imagePath=$imagePath")
        // 选图期间对方可能开始追问了：占不到位就不发，复制出来的图片删掉
        if (!reserveReply()) {
            java.io.File(imagePath).delete()
            return
        }
        chatBackgroundScope.launch(Dispatchers.IO) {
            var queued = false
            try {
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
                ReplyQueue.submitImage(companionId, imagePath)
                queued = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "sendImageMessage save failed", e)
                notifyProblem("图片发送失败: ${e.message?.take(50) ?: "未知错误"}")
            } finally {
                if (!queued) ReplyQueue.release(companionId)
            }
        }
    }

    /** 图片回复的实际流程（用户的图片消息已在库里），由 ReplyQueue 在轮到它时调用。 */
    private suspend fun runImageReply(imagePath: String) {
        turnState.reset()
        ReplyQueue.setTyping(companionId, true)
        try {
            ChatDebugLog.log("[VISION] runImageReply: start, path=$imagePath")
            SecureLog.i("VISION", "runImageReply: start, path=$imagePath")

            val history = contextResolver.getHistoryForAi(companionId)
            val companion = currentCompanion()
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
                    ChatDebugLog.log("[VISION] TOAST branch hit")
                    notifyProblem(toastMsg)
                    SecureLog.w("ChatViewModel", "AI image response is a toast: $toastMsg")
                } else {
                    ChatDebugLog.log("[VISION] normal reply branch, calling finalizeResponse")
                    responseFinalizer.finalizeResponse(
                        aiContent = aiContent,
                        reasoning = aiResponse.reasoningContent,
                        logMessage = "AI image response received"
                    )
                    ChatDebugLog.log("[VISION] finalizeResponse returned")
                }
            } else {
                ChatDebugLog.log("[VISION] SKIPPED - companion is null, no AI call made!")
            }
        } catch (e: CancellationException) {
            SecureLog.e("ChatViewModel", "Image API call cancelled", e)
            throw e
        } catch (e: Exception) {
            ChatDebugLog.log("[VISION] EXCEPTION: ${e.javaClass.simpleName}: ${e.message}")
            SecureLog.e("ChatViewModel", "sendImageMessage failed", e)
            val rawMessage = e.message ?: "发送失败"
            if (rawMessage.startsWith("[TOAST]")) {
                notifyProblem(rawMessage.removePrefix("[TOAST]"))
            } else {
                notifyProblem(rawMessage)
                // 错误消息仅通过UI事件展示，不存库——避免污染AI历史上下文
            }
        } finally {
            ReplyQueue.setTyping(companionId, false)
        }
        summarizeEarlierRounds()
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
    

    /**
     * 交给 ReplyQueue 的"干活的人"：队列轮到这个角色的回合时调用。
     * 这些代码在应用级的队列协程里跑，不随聊天页销毁；出问题记进日志，本页开着时显示在顶部。
     */
    private val replyWorker = object : ReplyQueue.Worker {
        override suspend fun replyToText(messageId: Long) {
            try {
                doSendMessage(messageId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SecureLog.e("ChatViewModel", "doSendMessage failed", e)
                notifyProblem("消息发送失败: ${e.message?.take(50) ?: "未知错误"}")
            }
        }

        override suspend fun replyToImage(imagePath: String) = runImageReply(imagePath)

        override suspend fun regenerate(target: ChatMessage) = runRegenerate(target)

        override suspend fun editAndReply(target: ChatMessage, newText: String) = runEditAndReply(target, newText)
    }

    // 必须放在所有属性初始化之后：登记完队列就可能立刻拿它去处理等着的回合
    init {
        ReplyQueue.attach(companionId, replyWorker)
    }

    override fun onCleared() {
        super.onCleared()
        // 离开聊天后别让语音继续在后台播
        com.lianyu.ai.uicommon.component.VoicePlayer.stop()
        // 取消 applicationApiScope：只停掉试听这类跟页面绑定的任务。
        // 回复的排队、等摘要、生成、追问都在 ReplyQueue（进程级）里，退出聊天页不受影响，
        // 重新进入聊天页时状态也还在。
        applicationApiScope.cancel()
        
        avatarUnsubscribe?.invoke()
        avatarUnsubscribe = null
        _reasoningText.value = ""
        _isReasoning.value = false
        _recentMessages.value = emptyList()
        _olderMessages.value = emptyList()
        _reachedEnd = false
        _hasMoreMessages.value = false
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
