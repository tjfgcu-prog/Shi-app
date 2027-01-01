package com.lianyu.ai.domain

/** 摘要的归属：单聊（按角色）或群聊（按群，每个群一份）。 */
enum class SummaryScope { COMPANION, GROUP }

/** 单聊交给摘要的一轮：用户发的内容 + 对方的整段回复（回复没生成出来时为空串）。 */
class SummaryRound(val userText: String, val replyText: String)

/**
 * 滚动摘要：每 5 轮对话，把「旧摘要 + 新 5 轮」合成新摘要。常开，不可关。
 * 一轮 = 用户发的消息 + 对方的整段回复（群聊是群里成员的回复），不管拆成几个气泡。
 *
 * 什么时候摘：
 * - 单聊：用户开始第 6 轮时摘前面 5 轮，内容按那时聊天记录里的样子（编辑、重新生成、撤回都算进去）；
 * - 群聊：每累积 5 轮就摘。
 *
 * 单聊写成角色第一人称的回忆（标题「【我的回忆】」），群聊是第三人称的记录（标题「【摘要】」）。
 *
 * 用哪个模型严格跟随全局模式（AI 页「云端或本地」）：
 * - 云端模式：后台并行生成，不让用户等，摘要最多 1000 字；
 * - 本地模式：进本地模型队列（摘要优先），用已加载的 GGUF 生成，摘要最多 400 字。
 * 由 feature:summary 实现。
 */
interface SummaryProvider {

    /** 注入提示词用的摘要块（带标题）；还没有摘要时返回空串。 */
    suspend fun getSummaryContext(scope: SummaryScope, id: Long): String

    /** 摘要原文，没有则返回空串（摘要页、备份导出用）。 */
    suspend fun getSummary(scope: SummaryScope, id: Long): String

    /** 手动写入摘要原文（摘要页修改、备份导入用），不改变"摘到哪了"。 */
    suspend fun setSummary(scope: SummaryScope, id: Long, summary: String)

    /** 删掉某个角色/群的摘要状态（清空聊天记录、删除角色/群时调用，聊天记录也一起没了）。 */
    suspend fun clear(scope: SummaryScope, id: Long)

    /** 清掉单聊角色的摘要、从现在起重新累计（聊天记录还在时用：摘要页清空、备份导入）。 */
    suspend fun restart(companionId: Long)

    /**
     * 群聊记录一轮对话。累积到 5 轮后自动开始摘要（受 5 分钟失败冷却限制）。
     *
     * @param replies 这一轮每个发言成员一项：(名字, 内容)
     */
    suspend fun recordGroupTurn(groupId: Long, userText: String, replies: List<Pair<String, String>>)

    /** 单聊：摘要已经覆盖到哪条消息的时间戳（含）；还没摘过为 0。 */
    suspend fun getCoveredUntil(companionId: Long): Long

    /**
     * 单聊：交来 [since]（刚读到的 [getCoveredUntil]）之后、不含当前这一轮的那些轮次。满 5 轮就开始摘要，
     * 成功后覆盖时间挪到 [until]（这些轮次最后一条消息的时间戳）。期间覆盖时间变过就丢弃这次结果。
     * 不满 5 轮、在冷却或已在摘要时什么都不做，下一轮再交。
     *
     * @param userName 「我的信息」里的姓名，没填传空串
     * @param userNote 「补充说明」（角色单独开了就用单独的），里面可能写着角色怎么称呼用户
     */
    suspend fun summarizeRounds(
        companionId: Long,
        ownerName: String,
        userName: String,
        userNote: String,
        rounds: List<SummaryRound>,
        since: Long,
        until: Long
    )
}
