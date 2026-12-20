package com.lianyu.ai.feature.chat.voice

import com.lianyu.ai.common.AppLog
import com.lianyu.ai.common.VoiceMessageCodec
import com.lianyu.ai.database.repository.ChatRepository
import com.lianyu.ai.network.tts.CrispAsrTtsProvider
import com.lianyu.ai.network.tts.SherpaLocalTtsProvider
import com.lianyu.ai.network.tts.VoiceAudioStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 聊天语音的合成队列（进程级，不随聊天页销毁而取消）。
 *
 * - 所有聊天语音（新回复、编辑后重新合成、长按"对方还在思考"重新合成）都排进同一条队伍，
 *   先到先合成，一次只合成一条，后来的排在最后，不会插队。
 * - 队首那条显示"正在说话……"，后面排队的显示"准备说……"，失败的显示"对方还在思考"，
 *   状态都记在 [VoiceSynthState] 里。
 * - 每一条都有自己的兜底（见 [synthesizeWithWatchdog]）：超时只放弃这一条并标记失败，
 *   下一条照常开始合成，不会因为前一条拖死后面的。
 */
object VoiceSynthQueue {
    private class Task(
        val messageId: Long,
        val companionId: Long,
        val text: String,
        val controller: ChatTtsController,
        val repository: ChatRepository
    ) {
        /** 消息已被删除/清空：这条的结果和状态都不再需要 */
        @Volatile
        var discarded = false

        /** 兜底超时放弃的原因（引擎自己返回失败时为 null），只用于写日志 */
        var failure: String? = null
    }

    /** 诊断日志：正式包也会记录，所以只写消息编号、状态、耗时，不写聊天内容。 */
    private fun log(msg: String) = AppLog.diag("VoiceQueue", "语音队列 · $msg")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val pending = ArrayDeque<Task>()
    private var current: Task? = null
    private var workerRunning = false

    /** 把一条消息的文字排进合成队伍。没有语音在合成时直接开始，否则排队等候。 */
    fun enqueue(
        messageId: Long,
        companionId: Long,
        text: String,
        controller: ChatTtsController,
        repository: ChatRepository
    ) {
        synchronized(lock) {
            // 同一条消息已经在队伍里（连点长按之类）：不重复排
            if (current?.messageId == messageId || pending.any { it.messageId == messageId }) {
                log("重复入队，已忽略 id=$messageId")
                return
            }
            pending.addLast(Task(messageId, companionId, text, controller, repository))
            val idle = !workerRunning
            VoiceSynthState.set(
                messageId,
                companionId,
                if (idle) VoiceSynthStatus.SYNTHESIZING else VoiceSynthStatus.WAITING
            )
            if (idle) {
                workerRunning = true
                scope.launch { runWorker() }
            }
        }
    }

    /** 停止排队：只对还在排队的有效（已经在合成的不能停），停止后显示"对方还在思考"。 */
    fun cancelWaiting(messageId: Long) {
        val task = synchronized(lock) {
            val index = pending.indexOfFirst { it.messageId == messageId }
            if (index < 0) null else pending.removeAt(index)
        } ?: return
        VoiceSynthState.set(task.messageId, task.companionId, VoiceSynthStatus.FAILED)
        log("停止排队 id=${task.messageId}，已改成「对方还在思考」")
    }

    /** 这条消息被删除了：从队伍里拿掉，正在合成的那条做完后结果作废，并清掉它的状态。 */
    fun discard(messageId: Long) {
        val hadState = VoiceSynthState.statusOf(messageId) != null
        val (wasQueued, wasRunning) = synchronized(lock) {
            val queued = pending.removeAll { it.messageId == messageId }
            val running = current?.takeIf { it.messageId == messageId }
            running?.discarded = true
            queued to (running != null)
        }
        VoiceSynthState.clear(messageId)
        if (hadState || wasQueued || wasRunning) {
            log("消息已删除，语音任务丢弃 id=$messageId（排队中=$wasQueued，正在合成=$wasRunning）")
        }
    }

    /** 这个角色的聊天记录被清空了：把它的消息全部从队伍里拿掉并清掉状态。 */
    fun discardCompanion(companionId: Long) {
        val (removedCount, wasRunning) = synchronized(lock) {
            val before = pending.size
            pending.removeAll { it.companionId == companionId }
            val removed = before - pending.size
            val running = current?.takeIf { it.companionId == companionId }
            running?.discarded = true
            removed to (running != null)
        }
        val clearedCount = VoiceSynthState.clearCompanion(companionId)
        if (removedCount > 0 || wasRunning || clearedCount > 0) {
            log("清空聊天记录，丢弃该角色的语音任务 角色=$companionId（排队=${removedCount}条，正在合成=$wasRunning，清掉状态=${clearedCount}条）")
        }
    }

    private suspend fun runWorker() {
        while (true) {
            val task = synchronized(lock) {
                val next = pending.removeFirstOrNull()
                current = next
                if (next == null) workerRunning = false
                next
            } ?: return
            // 轮到这一条了（排队时显示的是"准备说……"）
            if (!task.discarded) {
                VoiceSynthState.set(task.messageId, task.companionId, VoiceSynthStatus.SYNTHESIZING)
            }
            process(task)
            synchronized(lock) { if (current === task) current = null }
        }
    }

    private suspend fun process(task: Task) {
        if (task.discarded) {
            VoiceSynthState.clear(task.messageId)
            log("轮到时消息已被删除，跳过 id=${task.messageId}")
            return
        }
        val startedAt = System.currentTimeMillis()
        val result = try {
            synthesizeWithWatchdog(task)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            task.failure = "合成过程出现异常：${e.message}"
            null
        }

        if (task.discarded) {
            result?.let { VoiceAudioStore.delete(it.first) }
            VoiceSynthState.clear(task.messageId) // 消息已经没了，别留下状态
            log("合成期间消息已被删除，结果作废 id=${task.messageId}")
            return
        }
        if (result == null) {
            VoiceSynthState.set(task.messageId, task.companionId, VoiceSynthStatus.FAILED)
            val reason = task.failure ?: CrispAsrTtsProvider.lastError ?: SherpaLocalTtsProvider.lastError ?: "引擎返回失败"
            log("合成失败 id=${task.messageId}，已改成「对方还在思考」，原因=$reason")
            return
        }

        val (path, duration) = result
        val attached = try {
            task.repository.updateMessageAsVoice(task.messageId, VoiceMessageCodec.encode(duration, task.text), path)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VoiceAudioStore.delete(path)
            VoiceSynthState.set(task.messageId, task.companionId, VoiceSynthStatus.FAILED)
            log("合成好了但写入消息失败 id=${task.messageId}，已改成「对方还在思考」，原因=${e.message}")
            return
        }
        if (attached) {
            log("合成成功 id=${task.messageId}，耗时=${System.currentTimeMillis() - startedAt}ms，语音${duration}秒")
        } else {
            // 合成期间消息已经没了：结果作废
            VoiceAudioStore.delete(path)
            log("合成好了但消息已不存在，结果作废 id=${task.messageId}")
        }
        VoiceSynthState.clear(task.messageId)
    }

    /**
     * 单条兜底：从这条真正开始合成起，最多等 [ChatTtsController.synthTimeoutMs]。
     *
     * 本地语音引擎是底层原生代码，超时后没法强行打断它。所以超时只是"不再等它"：
     * 这一条标记失败，队伍继续往下走；引擎那边晚到的结果直接作废（文件删掉）。
     * 下一条会等引擎真正空出来（共用一把引擎锁）再开始，不会两条同时合成。
     * 如果引擎一直被前一条占着，这一条在"等引擎"阶段同样最多等一个兜底时长，之后也会标记失败。
     */
    private suspend fun synthesizeWithWatchdog(task: Task): Pair<String, Int>? {
        val timeoutMs = task.controller.synthTimeoutMs(task.text.length)
        val started = CompletableDeferred<Unit>()
        val abandoned = AtomicBoolean(false)

        val job = scope.async {
            val r = task.controller.synthesizeVoiceReply(task.text, beforeSynthesize = {
                if (abandoned.get()) {
                    false
                } else {
                    started.complete(Unit)
                    true
                }
            })
            if (abandoned.get()) {
                // 这条早已超时放弃：引擎晚到的结果作废
                r?.let {
                    VoiceAudioStore.delete(it.first)
                    log("超时放弃后引擎才返回，晚到的结果已作废 id=${task.messageId}")
                }
                null
            } else {
                r
            }
        }
        // 合成没经过"开始"这一步就结束了（如文本清洗后为空）也算开始过
        job.invokeOnCompletion { started.complete(Unit) }

        // 第一段：等引擎空出来（前一条超时遗留的合成可能还占着）
        if (withTimeoutOrNull(timeoutMs) { started.await() } == null) {
            abandoned.set(true)
            task.failure = "等引擎超过 ${timeoutMs / 1000} 秒（引擎被上一条超时遗留的合成占着），放弃"
            return null
        }
        // 第二段：真正合成
        val result = withTimeoutOrNull(timeoutMs) { job.await() }
        if (result != null) return result
        if (job.isCompleted) return null // 引擎自己返回了失败，不是超时

        abandoned.set(true)
        // 刚好在设置标记前一刻完成的：结果仍然有效
        if (job.isCompleted) return job.await()
        task.failure = "合成超过 ${timeoutMs / 1000} 秒，放弃这一条（引擎晚到的结果将作废）"
        return null
    }
}
