package com.lianyu.ai.domain

/**
 * 跨会话记忆提供者接口。
 *
 * 消费方：
 * - core:network/AiService（注入记忆上下文）
 * - feature:groupchat/GroupChatViewModel（提取并保存对话记忆）
 *
 * 实现方：feature:memory（MemoryManager）
 *
 * 通过 ServiceRegistry 绑定，消除 core:network → feature:memory 的非法依赖。
 */
interface MemoryProvider {
    /**
     * 初始化：加载持久化记忆到内存。幂等，可多次调用。
     */
    fun initialize()

    /**
     * 获取记忆上下文（注入 AI 对话）。
     *
     * @param companionId 角色ID（单聊时传入，群聊时为 null）
     * @param groupId 群聊ID（群聊时传入，单聊时为 null）
     * @param query 查询文本（当前用户消息）
     * @param limit 返回记忆数量限制
     * @return 格式化的记忆上下文字符串；无匹配时返回空串
     */
    suspend fun getMemoryContext(
        companionId: Long?,
        groupId: Long?,
        query: String,
        limit: Int = 5
    ): String

    /**
     * 从对话中提取并保存记忆。
     *
     * @param userInput 用户输入
     * @param aiResponse AI 回复
     * @param companionId 角色 ID
     * @param groupId 群聊 ID（群聊时传入，单聊时为 null）
     */
    suspend fun extractAndSaveFromConversation(
        userInput: String,
        aiResponse: String,
        companionId: Long,
        groupId: Long? = null
    )
    /** 获取剧情上下文（单聊）。无剧情摘要时返回空串。 */
    suspend fun getStoryContext(companionId: Long): String

    /** 记录一轮对话；累积到阈值后在后台生成滚动剧情摘要。 */
    suspend fun recordStoryTurn(companionId: Long, companionName: String, userInput: String, aiResponse: String)

    /** 清除某角色的剧情状态（清空聊天记录/删除角色时调用）。 */
    suspend fun clearStoryContext(companionId: Long)

    /** 读取某角色的剧情摘要原文，没有则返回空串（备份导出用）。 */
    suspend fun getStorySummary(companionId: Long): String

    /** 写入某角色的剧情摘要（备份导入用）。 */
    suspend fun setStorySummary(companionId: Long, summary: String)

    /**
     * 导出某个角色（传 [companionId]）或群聊（传 [groupId]）的全部记忆条目，
     * 序列化成 JSON 文本，不含向量；没有记忆时返回空串（备份导出用）。
     */
    suspend fun exportMemories(companionId: Long?, groupId: Long?): String

    /**
     * 用 [json]（[exportMemories] 的输出）替换某个角色或群聊的全部记忆条目，向量在此重新计算。
     * 格式不对时不改动现有记忆（备份导入用）。
     */
    suspend fun importMemories(companionId: Long?, groupId: Long?, json: String)

    /** 删除某个角色的全部记忆（含剧情摘要） */
    suspend fun deleteCompanionMemories(companionId: Long)

    /** 删除某个群聊的全部记忆 */
    suspend fun deleteGroupMemories(groupId: Long)
    
}

