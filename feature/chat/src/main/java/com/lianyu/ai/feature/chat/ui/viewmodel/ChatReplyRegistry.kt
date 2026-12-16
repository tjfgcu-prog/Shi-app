package com.lianyu.ai.feature.chat.ui.viewmodel

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap

/**
 * 进程级的「回复进度」「回复锁」和「失败提示」，不跟着聊天页的 ViewModel 走（跟 [com.lianyu.ai.feature.chat.voice.VoiceSynthState] 一个思路）。
 *
 * 为什么需要：回复生成在应用级作用域里跑，退出聊天页后仍会继续并存库；
 * 但再进聊天页时 ViewModel 是全新的，它不知道「这个角色还有一条回复在生成」。
 * - [isBusy]：新的 ViewModel 订阅它，就能继续显示"对方正在输入…"，不会看起来像消息丢了；
 * - [lockOf]：同一个角色的回复一次只做一条。新旧两个 ViewModel 各有一条流水线，
 *   用同一把锁排队，后来的回复一定能看到前一条回复（否则它的历史里缺了上一条，容易前后矛盾）。
 * - [postError]/[pendingError]/[takeError]：回复在聊天页关闭期间失败了，错误提示没人接收，
 *   就先留在这里，等聊天页（现有的或之后进来的）接手显示，免得用户只看到"消息没了"。
 */
object ChatReplyRegistry {
    private val inFlight = MutableStateFlow<Map<Long, Int>>(emptyMap())
    private val locks = ConcurrentHashMap<Long, Mutex>()
    private val pendingErrors = MutableStateFlow<Map<Long, String>>(emptyMap())

    /** 这个角色现在有没有回复在生成。 */
    fun isBusy(companionId: Long): Flow<Boolean> =
        inFlight.map { (it[companionId] ?: 0) > 0 }.distinctUntilChanged()

    /** 开始生成一条回复。必须恰好配一个 [end]（放在 finally 里）。 */
    fun begin(companionId: Long) {
        inFlight.update { it + (companionId to ((it[companionId] ?: 0) + 1)) }
    }

    /** 一条回复生成结束（成功、失败、取消都算）。 */
    fun end(companionId: Long) {
        inFlight.update { m ->
            val left = (m[companionId] ?: 0) - 1
            if (left > 0) m + (companionId to left) else m - companionId
        }
    }

    /** 这个角色的「回复锁」：持有它的才能开始生成下一条回复。 */
    fun lockOf(companionId: Long): Mutex = locks.getOrPut(companionId) { Mutex() }

    /** 回复在聊天页关闭期间失败了：留下提示，等聊天页（现有的或之后进来的）接手显示。 */
    fun postError(companionId: Long, message: String) {
        pendingErrors.update { it + (companionId to message) }
    }

    /** 这个角色待显示的失败提示；没有就是 null。 */
    fun pendingError(companionId: Long): Flow<String?> =
        pendingErrors.map { it[companionId] }.distinctUntilChanged()

    /** 取走（并清除）这个角色待显示的失败提示：谁显示了谁取。 */
    fun takeError(companionId: Long): String? {
        var taken: String? = null
        pendingErrors.update { m ->
            taken = m[companionId]
            m - companionId
        }
        return taken
    }
}
