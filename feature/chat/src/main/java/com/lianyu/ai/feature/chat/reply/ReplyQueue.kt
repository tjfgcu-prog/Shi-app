package com.lianyu.ai.feature.chat.reply

import com.lianyu.ai.common.AppLog
import com.lianyu.ai.common.ChatConstants
import com.lianyu.ai.common.SecureLog
import com.lianyu.ai.common.TimeoutBudgets
import com.lianyu.ai.database.model.ChatMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 回复队列：进程级，每个角色一条队伍（仿 [com.lianyu.ai.feature.chat.voice.VoiceSynthQueue]）。
 *
 * 为什么要有它：以前"合并窗口 → 等摘要 → 调模型"挂在聊天页（ViewModel）上，追问也是，
 * "对方正在输入…"的状态也只存在聊天页里。退出聊天页后这些都会随页面销毁：
 * 还没开始生成的消息永远没人回、追问丢掉、重新进来看不到"正在输入"。
 * 现在整个流程都在这里跑，聊天页只做两件事：发消息时「存库 + 入队」、读 [state] 显示状态。
 *
 * 规则：
 * - 每个角色一次只处理一个回合（一批用户文字 / 一张图 / 一次重新生成），后来的排在后面，不打断前面的。
 * - 文字消息：收到第一条后开 [TimeoutBudgets.CHAT_VM_BATCH_WINDOW_MS] 的合并窗口，窗口内连发的合成一批。
 * - 追问：回复完成后登记，等一小会儿；期间来了新消息就作废，一直没有新消息才发。
 * - 重新生成：队列里还有没做完的回合（含合并窗口、追问生成中）时拒绝，界面这时也是置灰的。
 * - 撤回：还在排队（含合并窗口）的用户消息被撤回后，处理回合时跳过它；一条都不剩就整个回合不跑。
 *
 * 真正干活的代码（拼提示词、调模型、分段发送……）仍在聊天页那边，通过 [Worker] 交给队列调用；
 * 每个聊天页进来时 [attach] 登记自己，队列处理下一个回合时总是用最新登记的那份。
 */
object ReplyQueue {

    private const val TAG = "ReplyQueue"

    /** 每个角色最多排多少条没处理的东西，满了拒绝新的（不阻塞）。 */
    private const val CAPACITY = 100

    /** 一批消息被拆成多个子批次时，子批次之间的间隔，避免 API 限流。 */
    private const val SUB_BATCH_GAP_MS = 300L

    /** 一个角色当前的回复状态，聊天页据此显示。 */
    data class LaneState(
        /** 正在生成/发送回复：显示"对方正在输入…" */
        val typing: Boolean = false,
        /** 本地模式：这条消息在等上一轮摘要做完：显示"正在整理摘要…" */
        val summarizing: Boolean = false,
        /** 正在重新生成 */
        val regenerating: Boolean = false,
        /** 文字生成期间：有回合在排队/合并窗口/生成/发送，或追问正在生成。此时"重新生成"置灰。 */
        val busy: Boolean = false
    )

    /** 一条已存库的用户文字消息：内容 + 它在库里的编号（用来分清"这一回合回复哪几条"）。 */
    class UserText(val content: String, val messageId: Long)

    /** 队列处理回合时调用的"干活的人"，由聊天页（ViewModel）实现。 */
    interface Worker {
        /** 回复一批用户文字消息（已在库里，按发送顺序）。 */
        suspend fun replyToText(batch: List<UserText>)

        /** 回复一张用户发的图片（已在库里）。 */
        suspend fun replyToImage(imagePath: String)

        /** 重新生成：删掉 [target] 并重新回复。 */
        suspend fun regenerate(target: ChatMessage)
    }

    private sealed interface Item {
        class Text(val text: UserText) : Item
        class Image(val path: String) : Item
        class Regenerate(val target: ChatMessage) : Item
    }

    private class FollowUp(val delayMs: Long, val block: suspend () -> Unit)

    private class Lane(val companionId: Long) {
        val channel = Channel<Item>(capacity = CAPACITY)
        val state = MutableStateFlow(LaneState())

        /** 保护下面的 [pending]、[followUpRunning] 和 [recalled]。 */
        val lock = Any()

        @Volatile
        var worker: Worker? = null

        /** 登记着的追问；只有队伍的协程会读写它（登记发生在回合里面）。 */
        @Volatile
        var followUp: FollowUp? = null

        /** 已入队、还没处理完的条数（含正在处理的）。 */
        var pending = 0

        var followUpRunning = false

        /** 排队期间被撤回的用户消息编号；队伍空下来就清空。 */
        val recalled = HashSet<Long>()
    }

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, throwable ->
            SecureLog.e(TAG, "回复队列未捕获异常", throwable)
        }
    )

    private val lanes = HashMap<Long, Lane>()

    private fun log(msg: String) = AppLog.diag(TAG, "回复队列 · $msg")

    private fun lane(companionId: Long): Lane = synchronized(lanes) {
        lanes.getOrPut(companionId) { Lane(companionId).also { runLane(it) } }
    }

    // ── 给聊天页用的接口 ──

    /** 某个角色当前的回复状态（进程级，退出再进聊天页仍是同一份）。 */
    fun state(companionId: Long): StateFlow<LaneState> = lane(companionId).state.asStateFlow()

    /** 聊天页进来时登记；队列处理下一个回合时用最新登记的那份。 */
    fun attach(companionId: Long, worker: Worker) {
        lane(companionId).worker = worker
    }

    /** 用户文字消息（已存库，[messageId] 是它在库里的编号）入队。队伍满了返回 false。 */
    fun submitText(companionId: Long, content: String, messageId: Long): Boolean =
        enqueue(lane(companionId), Item.Text(UserText(content, messageId)), rejectIfBusy = false)

    /** 用户图片消息（已存库）入队。队伍满了返回 false。 */
    fun submitImage(companionId: Long, imagePath: String): Boolean =
        enqueue(lane(companionId), Item.Image(imagePath), rejectIfBusy = false)

    /** 重新生成入队。队列里还有没做完的回合时返回 false（不排队，界面上这时也是置灰的）。 */
    fun submitRegenerate(companionId: Long, target: ChatMessage): Boolean =
        enqueue(lane(companionId), Item.Regenerate(target), rejectIfBusy = true)

    /** 用户撤回了一条消息：它如果还在排队，处理回合时会被跳过。已经开始生成的回合拦不住。 */
    fun discard(companionId: Long, messageId: Long) {
        val lane = lane(companionId)
        synchronized(lane.lock) {
            if (lane.pending > 0) lane.recalled.add(messageId)
        }
    }

    fun setTyping(companionId: Long, typing: Boolean) {
        lane(companionId).state.update { it.copy(typing = typing) }
    }

    fun setSummarizing(companionId: Long, summarizing: Boolean) {
        lane(companionId).state.update { it.copy(summarizing = summarizing) }
    }

    fun setRegenerating(companionId: Long, regenerating: Boolean) {
        lane(companionId).state.update { it.copy(regenerating = regenerating) }
    }

    /**
     * 登记一条追问：当前回合结束后等 [delayMs]，期间来了新消息就作废，否则执行 [block]。
     * 只在回合里面调用（回复落地时）；每个回合开始时旧的登记会被清掉。
     */
    fun scheduleFollowUp(companionId: Long, delayMs: Long, block: suspend () -> Unit) {
        lane(companionId).followUp = FollowUp(delayMs, block)
    }

    // ── 队伍内部 ──

    private fun enqueue(lane: Lane, item: Item, rejectIfBusy: Boolean): Boolean {
        synchronized(lane.lock) {
            if (rejectIfBusy && isBusyLocked(lane)) return false
            if (!lane.channel.trySend(item).isSuccess) return false
            lane.pending++
            publishBusyLocked(lane)
        }
        return true
    }

    private fun isBusyLocked(lane: Lane): Boolean = lane.pending > 0 || lane.followUpRunning

    private fun publishBusyLocked(lane: Lane) {
        val busy = isBusyLocked(lane)
        lane.state.update { it.copy(busy = busy) }
    }

    private fun runLane(lane: Lane) {
        scope.launch {
            log("队伍启动 companion=${lane.companionId}")
            var carry: Item? = null
            while (true) {
                try {
                    val first = carry ?: nextItem(lane)
                    carry = when (first) {
                        is Item.Text -> processTexts(lane, first)
                        is Item.Image -> {
                            runTurn(lane, 1) { it.replyToImage(first.path) }
                            null
                        }
                        is Item.Regenerate -> {
                            runTurn(lane, 1) { it.regenerate(first.target) }
                            null
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    SecureLog.e(TAG, "队伍循环异常 companion=${lane.companionId}", e)
                    delay(1000L)
                }
            }
        }
    }

    /**
     * 取下一个要处理的东西。有登记的追问时：等 [FollowUp.delayMs]，等到新消息就作废追问并返回它，
     * 一直没有才执行追问。用轮询而不是"超时取消 receive"，避免取消和收到同时发生时丢消息。
     */
    private suspend fun nextItem(lane: Lane): Item {
        val followUp = lane.followUp
        if (followUp != null) {
            val deadline = System.currentTimeMillis() + followUp.delayMs
            while (System.currentTimeMillis() < deadline) {
                val next = lane.channel.tryReceive()
                if (next.isSuccess) {
                    lane.followUp = null
                    log("追问作废（来了新消息） companion=${lane.companionId}")
                    return next.getOrThrow()
                }
                delay(ChatConstants.MESSAGE_BATCH_POLL_INTERVAL_MS)
            }
            lane.followUp = null
            runFollowUp(lane, followUp)
        }
        return lane.channel.receive()
    }

    private suspend fun runFollowUp(lane: Lane, followUp: FollowUp) {
        synchronized(lane.lock) {
            lane.followUpRunning = true
            publishBusyLocked(lane)
        }
        log("追问开始 companion=${lane.companionId}")
        try {
            followUp.block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SecureLog.w(TAG, "追问失败 companion=${lane.companionId}: ${e.message}")
        } finally {
            synchronized(lane.lock) {
                lane.followUpRunning = false
                publishBusyLocked(lane)
            }
        }
    }

    /**
     * 处理一批文字消息：先开合并窗口收集连发的消息，再按每批上限拆成子批次逐个处理。
     * 窗口里遇到图片/重新生成就停止收集，作为下一个回合返回（顺序不变）。
     */
    private suspend fun processTexts(lane: Lane, first: Item.Text): Item? {
        val batch = mutableListOf(first.text)
        var carry: Item? = null

        val windowStart = System.currentTimeMillis()
        while (carry == null && System.currentTimeMillis() - windowStart < TimeoutBudgets.CHAT_VM_BATCH_WINDOW_MS) {
            val next = lane.channel.tryReceive()
            if (next.isFailure) {
                delay(ChatConstants.MESSAGE_BATCH_POLL_INTERVAL_MS)
                continue
            }
            val item = next.getOrThrow()
            if (item is Item.Text) batch.add(item.text) else carry = item
        }

        // 窗口结束后再排空一次残余（边界情况：delay 期间刚好到达的消息）
        while (carry == null) {
            val extra = lane.channel.tryReceive()
            if (extra.isFailure) break
            val item = extra.getOrThrow()
            if (item is Item.Text) batch.add(item.text) else carry = item
        }

        // 单批次最多 MESSAGE_BATCH_MAX_SIZE 条，超出的拆成后续子批次（不丢任何消息）
        val subBatches = batch.chunked(ChatConstants.MESSAGE_BATCH_MAX_SIZE)
        for ((index, sub) in subBatches.withIndex()) {
            if (index > 0) delay(SUB_BATCH_GAP_MS)
            // 排队期间被撤回的消息不再回复；整批都撤回了就不跑这个回合
            val live = synchronized(lane.lock) { sub.filter { it.messageId !in lane.recalled } }
            if (live.isEmpty()) {
                log("整批消息都已撤回，跳过 companion=${lane.companionId} 条数=${sub.size}")
                finishItems(lane, sub.size)
                continue
            }
            log("处理文字回合 companion=${lane.companionId} 子批次=${index + 1}/${subBatches.size} 条数=${live.size}")
            runTurn(lane, sub.size) { it.replyToText(live) }
        }
        return carry
    }

    /** 跑一个回合。不管成功失败，都把这个回合的状态收尾、把条数扣掉。 */
    private suspend fun runTurn(lane: Lane, items: Int, body: suspend (Worker) -> Unit) {
        // 新回合开始：上一回合登记的追问已经过时
        lane.followUp = null
        try {
            val worker = lane.worker
            if (worker == null) {
                SecureLog.w(TAG, "没有登记的聊天页，回合跳过 companion=${lane.companionId}")
            } else {
                body(worker)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SecureLog.e(TAG, "回合处理失败 companion=${lane.companionId}", e)
        } finally {
            lane.state.update { it.copy(typing = false, summarizing = false, regenerating = false) }
            finishItems(lane, items)
        }
    }

    /** 这几条已处理完（或被跳过）：把条数扣掉，队伍空了就清掉撤回记录。 */
    private fun finishItems(lane: Lane, items: Int) {
        synchronized(lane.lock) {
            lane.pending -= items
            if (lane.pending == 0) lane.recalled.clear()
            publishBusyLocked(lane)
        }
    }
}
