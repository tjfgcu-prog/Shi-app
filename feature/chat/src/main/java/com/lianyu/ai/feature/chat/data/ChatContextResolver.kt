package com.lianyu.ai.feature.chat.data

import com.lianyu.ai.common.AppSettingsStore
import com.lianyu.ai.common.ChatConstants
import com.lianyu.ai.common.SecureLog
import com.lianyu.ai.database.model.ChatMessage
import com.lianyu.ai.database.repository.ChatRepository
import com.lianyu.ai.database.repository.filterDecrypted

/**
 * 统一解析聊天上下文配置，解决 ViewModel/AiService 中上下文数值硬编码、
 * 与用户设置不一致的问题。
 *
 * - 读取 [AppSettingsStore] 中的 contextLimit（AI 侧历史条数不再另设上限，完全跟随用户设置）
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
    }

    /** 实际用于数据库拉取的条数：就是用户设置的上下文条数（至少 1 条），不再另设上限 */
    private suspend fun getEffectiveFetchLimit(): Int = appSettingsStore.getContextLimit().coerceAtLeast(1)

    /** 用于 AI 请求的历史消息：条数跟随用户设置的上下文条数。 */
    suspend fun getHistoryForAi(companionId: Long): List<ChatMessage> =
        getShortHistoryForAi(companionId, getEffectiveFetchLimit())

    /** 按指定条数取最近消息：追问、本地拼历史、摘要等用 */
    suspend fun getShortHistoryForAi(companionId: Long, shortLimit: Int): List<ChatMessage> {
        return chatRepository.getRecentMessagesSync(companionId, shortLimit).filterDecrypted()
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
