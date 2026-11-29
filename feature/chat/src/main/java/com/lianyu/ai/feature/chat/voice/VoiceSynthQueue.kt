package com.lianyu.ai.feature.chat.voice

import com.lianyu.ai.common.SecureLog
import com.lianyu.ai.common.VoiceMessageCodec
import com.lianyu.ai.database.repository.ChatRepository
import com.lianyu.ai.feature.chat.ui.viewmodel.ChatDebugLog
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
    }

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
            if (current?.messageId == messageId || pending.any { it.messageId == messageId }) return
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
    }

    /** 这条消息被删除了：从队伍里拿掉，正在合成的那条做完后结果作废，并清掉它的状态。 */
    fun discard(messageId: Long) {
        synchronized(lock) {
            pending.removeAll { it.messageId == messageId }
            current?.takeIf { it.messageId == messageId }?.discarded = true
        }
        VoiceSynthState.clear(messageId)
    }

    /** 这个角色的聊天记录被清空了：把它的消息全部从队伍里拿掉并清掉状态。 */
    fun discardCompanion(companionId: Long) {
        synchronized(lock) {
            pending.removeAll { it.companionId == companionId }
            current?.takeIf { it.companionId == companionId }?.discarded = true
        }
        VoiceSynthState.clearCompanion(companionId)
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
            return
        }
        val startedAt = System.currentTimeMillis()
        val result = try {
            synthesizeWithWatchdog(task)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SecureLog.w("VoiceSynthQueue", "synthesis crashed for id=${task.messageId}: ${e.message}")
            null
        }

        if (task.discarded) {
            result?.let { VoiceAudioStore.delete(it.first) }
            VoiceSynthState.clear(task.messageId) // 消息已经没了，别留下状态
            return
        }
        if (result == null) {
            VoiceSynthState.set(task.messageId, task.companionId, VoiceSynthStatus.FAILED)
            SecureLog.w("VoiceSynthQueue", "voice synthesis failed (id=${task.messageId})")
            ChatDebugLog.log("[TTS] 语音合成失败/超时 id=${task.messageId}, 原因=${CrispAsrTtsProvider.lastError ?: SherpaLocalTtsProvider.lastError}")
            return
        }

        val (path, duration) = result
        val attached = try {
            task.repository.updateMessageAsVoice(task.messageId, VoiceMessageCodec.encode(duration, task.text), path)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SecureLog.w("VoiceSynthQueue", "attach voice failed for id=${task.messageId}: ${e.message}")
            VoiceAudioStore.delete(path)
            VoiceSynthState.set(task.messageId, task.companionId, VoiceSynthStatus.FAILED)
            return
        }
        if (attached) {
            ChatDebugLog.log("[TTS] 语音合成成功 id=${task.messageId}, 耗时=${System.currentTimeMillis() - startedAt}ms, 语音${duration}秒")
        } else {
            // 合成期间消息已经没了：结果作废
            VoiceAudioStore.delete(path)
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
        val timeoutMs = task.controller.synthTimeoutMs()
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
                r?.let { VoiceAudioStore.delete(it.first) }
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
            return null
        }
        // 第二段：真正合成
        val result = withTimeoutOrNull(timeoutMs) { job.await() }
        if (result != null) return result
        if (job.isCompleted) return null // 引擎自己返回了失败，不是超时

        abandoned.set(true)
        // 刚好在设置标记前一刻完成的：结果仍然有效
        return if (job.isCompleted) job.await() else null
    }
}
