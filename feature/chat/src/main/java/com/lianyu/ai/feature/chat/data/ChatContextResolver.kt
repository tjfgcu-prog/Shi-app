package com.lianyu.ai.feature.chat.data

import com.lianyu.ai.common.AppSettingsStore
import com.lianyu.ai.common.ChatConstants
import com.lianyu.ai.common.SecureLog
import com.lianyu.ai.common.VoiceMessageCodec
import com.lianyu.ai.database.model.ChatMessage
import com.lianyu.ai.database.repository.ChatRepository
import com.lianyu.ai.database.repository.filterDecrypted

/**
 * 统一解析聊天上下文配置，解决 ViewModel/AiService 中上下文数值硬编码、
 * 与用户设置不一致的问题。
 *
 * - 读取 [AppSettingsStore] 中的 contextLimit（AI 侧历史条数不再另设上限，完全跟随用户设置）
 * - 提供 decrypted history 的轻量 LRU 缓存，避免同一 companion 在连续多轮中重复解密
 */
class ChatContextResolver(
    private val appSettingsStore: AppSettingsStore,
    private val chatRepository: ChatRepository
) {

    companion object {
        // 数值常量已收敛到 ChatConstants，此处保留文档注释。
        /**
         * UI 层内存中保留的最大消息条数（older + recent）。
         * 超过时丢弃最旧的历史，避免 LazyColumn + StateFlow 组合导致内存持续增长。
         */
        const val MAX_UI_MESSAGES = ChatConstants.MAX_UI_MESSAGES

        private const val CONTEXT_CACHE_SIZE = ChatConstants.CONTEXT_CACHE_SIZE
    }

    /** 缓存 key = companionId，value = 最近一次解析出的上下文（按 lastMessageId 失效） */
    private val contextCache = object : LinkedHashMap<Long, Pair<Long, List<ChatMessage>>>(
        CONTEXT_CACHE_SIZE, 0.75f, true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Pair<Long, List<ChatMessage>>>?): Boolean {
            return size > CONTEXT_CACHE_SIZE
        }
    }

    private val cacheLock = Any()

    /** 用户设置的原始上下文条数上限（1..10000） */
    suspend fun getContextLimit(): Int = appSettingsStore.getContextLimit()

    /** 实际用于数据库拉取的条数：就是用户设置的上下文条数（至少 1 条），不再另设上限 */
    suspend fun getEffectiveFetchLimit(): Int = getContextLimit().coerceAtLeast(1)



    /**
     * 获取用于 AI 请求的历史消息。
     * 结果会按 lastMessageId 做短期缓存，连续多轮对话可减少重复解密。
     */
    suspend fun getHistoryForAi(companionId: Long): List<ChatMessage> {
        val limit = getEffectiveFetchLimit()
        val lastMessage = chatRepository.getRecentMessagesSync(companionId, 1).firstOrNull()
        val lastMessageId = lastMessage?.id ?: 0L

        synchronized(cacheLock) {
            val cached = contextCache[companionId]
            if (cached != null && cached.first == lastMessageId) {
                SecureLog.d("ChatContextResolver", "AI context cache hit for companion=$companionId")
                return cached.second
            }
        }

        SecureLog.d("ChatContextResolver", "Fetching AI context for companion=$companionId, limit=$limit")
        val history = chatRepository.getRecentMessagesSync(companionId, limit).filterDecrypted().map { it.forAi() }
        synchronized(cacheLock) {
            contextCache[companionId] = lastMessageId to history
        }
        return history
    }

    /** 获取追问/重生成等辅助流程使用的少量最近历史 */
    suspend fun getShortHistoryForAi(companionId: Long, shortLimit: Int): List<ChatMessage> {
        return chatRepository.getRecentMessagesSync(companionId, shortLimit).filterDecrypted().map { it.forAi() }
    }

    /**
     * 给 AI 看的历史里，语音消息只留原文：库里存的是「[语音] 5"」+ 分隔符 + 原文，
     * 原样喂给模型，它会把时长前缀当成对话内容。
     */
    private fun ChatMessage.forAi(): ChatMessage =
        if (content.startsWith("[语音]")) copy(content = VoiceMessageCodec.plainText(content)) else this

    /** 清空指定 companion 的上下文缓存；退出聊天时调用 */
    fun clearCache(companionId: Long) {
        synchronized(cacheLock) {
            contextCache.remove(companionId)
        }
    }



    /**
     * 对 UI 消息列表做上限保护。
     * 返回裁剪后的列表（保留最近的 [MAX_UI_MESSAGES] 条），以及是否发生了裁剪。
     */
    fun capUiMessages(allMessages: List<ChatMessage>): Pair<List<ChatMessage>, Boolean> {
        if (allMessages.size <= MAX_UI_MESSAGES) return allMessages to false
        val dropped = allMessages.size - MAX_UI_MESSAGES
        SecureLog.w("ChatContextResolver", "UI messages capped: dropped $dropped oldest messages")
        return allMessages.takeLast(MAX_UI_MESSAGES) to true
    }
}
