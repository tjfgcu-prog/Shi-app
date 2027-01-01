package com.lianyu.ai.common

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * 本地文字模型的排队（进程级）。单聊、群聊、主动消息和摘要都在这里排，一次只做一个：
 *
 * - 摘要最优先，其余按来的先后；
 * - 正在做的不打断；
 * - 语音合成另排一条队，每开一条新的之前先等这里空了（见 [awaitIdle]）。
 *
 * 云端模式的文字生成不进这里。调用方自己的超时应放在 [withTurn] 的 block 里面，轮到了才开始计时。
 */
object LocalModelQueue {
    enum class Priority { SUMMARY, TEXT }

    private val lock = Any()
    private var running = false
    private val summaryWaiters = ArrayDeque<CompletableDeferred<Unit>>()
    private val textWaiters = ArrayDeque<CompletableDeferred<Unit>>()

    private val _busy = MutableStateFlow(false)
    /** 有文字或摘要在做（排队的前面一定有正在做的）。 */
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _pendingSummaries = MutableStateFlow<Set<String>>(emptySet())
    /** 在排队或正在做的摘要（键见 [summaryKey]），聊天页据此区分"正在整理摘要"和"排队中"。 */
    val pendingSummaries: StateFlow<Set<String>> = _pendingSummaries.asStateFlow()

    fun summaryKey(group: Boolean, id: Long): String = if (group) "GROUP_$id" else "COMPANION_$id"

    /** 等到没有任何文字、摘要在做或在排队。 */
    suspend fun awaitIdle() {
        busy.first { !it }
    }

    /**
     * 排到自己了再执行 [block]。
     *
     * @param pendingSummary 这是哪个角色/群的摘要（排队期间就算"在整理摘要"）；文字生成传 null
     * @param onQueued 需要排队时调用
     * @param onStart 轮到自己时调用
     */
    suspend fun <T> withTurn(
        priority: Priority,
        pendingSummary: String? = null,
        onQueued: () -> Unit = {},
        onStart: () -> Unit = {},
        block: suspend () -> T
    ): T {
        pendingSummary?.let { key -> _pendingSummaries.update { it + key } }
        try {
            acquire(priority, onQueued)
            try {
                onStart()
                return block()
            } finally {
                synchronized(lock) { releaseLocked() }
            }
        } finally {
            pendingSummary?.let { key -> _pendingSummaries.update { it - key } }
        }
    }

    private suspend fun acquire(priority: Priority, onQueued: () -> Unit) {
        val queue = if (priority == Priority.SUMMARY) summaryWaiters else textWaiters
        // null = 空闲，直接占上
        val waiter = synchronized(lock) {
            if (!running) {
                running = true
                _busy.value = true
                null
            } else {
                CompletableDeferred<Unit>().also { queue.addLast(it) }
            }
        } ?: return
        try {
            onQueued()
            waiter.await()
        } catch (e: CancellationException) {
            synchronized(lock) {
                // 不在队里说明刚好轮到了它：把位子让给下一个
                if (!queue.remove(waiter)) releaseLocked()
            }
            throw e
        }
    }

    private fun releaseLocked() {
        val next = summaryWaiters.removeFirstOrNull() ?: textWaiters.removeFirstOrNull()
        if (next != null) {
            next.complete(Unit)
        } else {
            running = false
            _busy.value = false
        }
    }
}
