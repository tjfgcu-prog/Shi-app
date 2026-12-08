package com.lianyu.ai.domain

import kotlinx.coroutines.flow.StateFlow

/** 摘要的归属：单聊（按角色）或群聊（按群，每个群一份）。 */
enum class SummaryScope { COMPANION, GROUP }

/**
 * 滚动摘要：每累积 5 轮对话，把「旧摘要 + 新 5 轮」合成新摘要。常开，不可关。
 * 一轮 = 用户这次发的（合并后的）消息 + 对方的整段回复（群聊是群里成员的回复），不管拆成几个气泡。
 *
 * 用哪个模型严格跟随全局模式（AI 页「云端或本地」）：
 * - 云端模式：后台并行生成，不让用户等，摘要最多 1000 字；
 * - 本地模式：排队，用已加载的 GGUF 生成，摘要最多 400 字；本地摘要没做完时，下一条消息要先等。
 * 由 feature:summary 实现。
 */
interface SummaryProvider {

    /** 注入提示词用的摘要块（带「【摘要】」标题）；还没有摘要时返回空串。 */
    suspend fun getSummaryContext(scope: SummaryScope, id: Long): String

    /** 摘要原文，没有则返回空串（摘要页、备份导出用）。 */
    suspend fun getSummary(scope: SummaryScope, id: Long): String

    /** 手动写入摘要原文（摘要页修改、备份导入用），保留还没摘要的待处理轮次。 */
    suspend fun setSummary(scope: SummaryScope, id: Long, summary: String)

    /** 清空某个角色/群的摘要和待摘要轮次（清空聊天记录、删除角色/群、备份导入时调用）。 */
    suspend fun clear(scope: SummaryScope, id: Long)

    /**
     * 记录一轮对话。累积到 5 轮后自动开始摘要（受 5 分钟失败冷却限制）。
     *
     * @param ownerName 单聊传角色名；群聊传 null
     * @param userText 用户这一轮发的（合并后的）内容
     * @param replies 这一轮的回复：(说话人名字, 内容)，单聊 1 项，群聊每个发言成员 1 项
     */
    suspend fun recordTurn(
        scope: SummaryScope,
        id: Long,
        ownerName: String?,
        userText: String,
        replies: List<Pair<String, String>>
    )

    /** 还没被摘要覆盖的已完成轮次数。上次摘要失败时用它决定本地多带几轮更早的历史。 */
    suspend fun getUncoveredTurnCount(scope: SummaryScope, id: Long): Int

    /** 本地模式：有摘要在排队或生成时为 true（聊天里据此显示「正在整理摘要…」）。 */
    val localSummaryBusy: StateFlow<Boolean>

    /** 挂起直到本地摘要队列空闲。内部有超时保护，超时就放行，不会卡住聊天。 */
    suspend fun awaitLocalSummaryIdle()
}
