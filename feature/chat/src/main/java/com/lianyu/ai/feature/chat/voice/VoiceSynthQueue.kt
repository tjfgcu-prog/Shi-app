package com.lianyu.ai.feature.chat.voice

import com.lianyu.ai.common.AppLog
import com.lianyu.ai.common.LocalModelQueue
import com.lianyu.ai.common.VoiceMessageCodec
import com.lianyu.ai.database.repository.ChatRepository
import com.lianyu.ai.network.tts.CrispAsrTtsProvider
import com.lianyu.ai.network.tts.SherpaLocalTtsProvider
import com.lianyu.ai.network.tts.TtsStuck
import com.lianyu.ai.network.tts.VoiceAudioStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 聊天语音的合成队列（进程级，不随聊天页销毁而取消）。
 *
 * - 所有聊天语音（新回复、编辑后重新合成、长按"对方还在思考"重新合成）都排进同一条队伍，
 *   先到先合成，一次只合成一条，后来的排在最后，不会插队。
 * - 本地语音排在本地文字和摘要后面：它们都做完才开下一条（[LocalModelQueue]）；开始后来了文字照样同时跑。
 * - 队首那条显示"正在说话……"，后面排队的显示"准备说……"，失败的显示"对方还在思考"，
 *   状态都记在 [VoiceSynthState] 里。
 * - 正常合成不限时；引擎报错这一条立即失败。引擎卡死（[TtsStuck]）后，这条和之后的都按失败处理。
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
            // 真正开始时才显示"正在说话……"
            VoiceSynthState.set(messageId, companionId, VoiceSynthStatus.WAITING)
            if (!workerRunning) {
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
            val head = synchronized(lock) {
                val next = pending.firstOrNull()
                if (next == null) workerRunning = false
                next
            } ?: return
            // 本地语音等文字和摘要都做完再开下一条；等的时候它还在队里，可以"停止排队"
            if (!head.controller.isCloudVoice && !TtsStuck.stuck.value) LocalModelQueue.awaitIdle()
            val task = synchronized(lock) {
                pending.removeFirstOrNull().also { current = it }
            } ?: continue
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
        var failure: String? = null
        val result = try {
            task.controller.synthesizeVoiceReply(task.text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = "合成过程出现异常：${e.message}"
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
            val reason = if (TtsStuck.stuck.value) TtsStuck.MESSAGE
                else failure ?: CrispAsrTtsProvider.lastError ?: SherpaLocalTtsProvider.lastError ?: "引擎返回失败"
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
}
