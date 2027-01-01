package com.lianyu.ai.feature.chat.reply

import com.lianyu.ai.common.AppLog
import com.lianyu.ai.common.BackgroundGeneration
import com.lianyu.ai.common.ChatConstants
import com.lianyu.ai.common.SecureLog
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
import kotlinx.coroutines.launch

/**
 * 回复队列：进程级，每个角色一条队伍（仿 [com.lianyu.ai.feature.chat.voice.VoiceSynthQueue]）。
 *
 * 为什么要有它：以前"等摘要 → 调模型"挂在聊天页（ViewModel）上，追问也是，
 * "对方正在输入…"的状态也只存在聊天页里。退出聊天页后这些都会随页面销毁：
 * 还没开始生成的消息永远没人回、追问丢掉、重新进来看不到"正在输入"。
 * 现在整个流程都在这里跑，聊天页只做两件事：发消息时「存库 + 入队」、读 [state] 显示状态。
 *
 * 规则：
 * - 每个角色同一时间只有一个回合（一条用户文字 / 一张图 / 一次重新生成），不能连发：
 *   回合开始前先 [reserve] 占位，忙着（含追问、后台主动消息生成中）就占不到；界面这时发送键是灰的、长按菜单打不开。
 * - 追问：回复完成后登记，等一小会儿；期间来了新消息就作废，一直没有新消息才发。
 *
 * 真正干活的代码（拼提示词、调模型、分段发送……）仍在聊天页那边，通过 [Worker] 交给队列调用；
 * 每个聊天页进来时 [attach] 登记自己，队列处理下一个回合时总是用最新登记的那份。
 */
object ReplyQueue {

    private const val TAG = "ReplyQueue"

    /** 一个角色当前的回复状态，聊天页据此显示。 */
    data class LaneState(
        /** 正在生成/发送回复（含追问、主动消息）：显示"对方正在输入…" */
        val typing: Boolean = false,
        /** 本地模式：在本地模型队列里等着：显示"排队中"（在等自己的摘要时显示"正在整理摘要…"） */
        val queued: Boolean = false,
        /** 文字排队或生成期间。此时发送键置灰、长按菜单打不开。 */
        val busy: Boolean = false
    )

    /** 队列处理回合时调用的"干活的人"，由聊天页（ViewModel）实现。 */
    interface Worker {
        /** 回复编号为 [messageId] 的用户文字消息（已在库里）。 */
        suspend fun replyToText(messageId: Long)

        /** 回复一张用户发的图片（已在库里）。 */
        suspend fun replyToImage(imagePath: String)

        /** 重新生成：删掉最新一次回复（[target] 是其中一个气泡）并重新回复。 */
        suspend fun regenerate(target: ChatMessage)

        /** 用户改了自己最新发的那条消息：改成 [newText] 后，它下面的回复全部重新生成。 */
        suspend fun editAndReply(target: ChatMessage, newText: String)
    }

    private sealed interface Item {
        class Text(val messageId: Long) : Item
        class Image(val path: String) : Item
        class Regenerate(val target: ChatMessage) : Item
        class Edit(val target: ChatMessage, val newText: String) : Item
    }

    private class FollowUp(val delayMs: Long, val block: suspend () -> Unit)

    private class Lane(val companionId: Long) {
        /** 占到位的那个回合；一次最多一个。 */
        val channel = Channel<Item>(capacity = 1)
        val state = MutableStateFlow(LaneState())

        /** 保护下面几个标记。 */
        val lock = Any()

        @Volatile
        var worker: Worker? = null

        /** 登记着的追问：回合里登记，队伍协程等到时间执行；撤回时清掉。 */
        @Volatile
        var followUp: FollowUp? = null

        /** 有回合占着位（从发出那一刻到回复做完）。 */
        var turnTaken = false

        var followUpRunning = false

        /** 自己发起的生成：正在生成 / 在本地模型队列里等着。 */
        var typing = false
        var queued = false
    }

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, throwable ->
            SecureLog.e(TAG, "回复队列未捕获异常", throwable)
        }
    )

    private val lanes = HashMap<Long, Lane>()

    init {
        // 后台主动消息开始/结束时，对应角色的状态跟着变
        scope.launch {
            BackgroundGeneration.state.collect {
                val all = synchronized(lanes) { lanes.values.toList() }
                all.forEach { lane -> synchronized(lane.lock) { publishLocked(lane) } }
            }
        }
    }

    private fun log(msg: String) = AppLog.diag(TAG, "回复队列 · $msg")

    private fun lane(companionId: Long): Lane = synchronized(lanes) {
        lanes.getOrPut(companionId) {
            Lane(companionId).also {
                synchronized(it.lock) { publishLocked(it) }
                runLane(it)
            }
        }
    }

    // ── 给聊天页用的接口 ──

    /** 某个角色当前的回复状态（进程级，退出再进聊天页仍是同一份）。 */
    fun state(companionId: Long): StateFlow<LaneState> = lane(companionId).state.asStateFlow()

    /** 聊天页进来时登记；队列处理下一个回合时用最新登记的那份。 */
    fun attach(companionId: Long, worker: Worker) {
        lane(companionId).worker = worker
    }

    /**
     * 发消息前先占位：队伍空闲才返回 true，并立刻置为忙（发送键随即置灰）。
     * 占到位后必须接着调 [submitText] / [submitImage] 入队，不发了就 [release]。
     */
    fun reserve(companionId: Long): Boolean {
        val lane = lane(companionId)
        synchronized(lane.lock) {
            if (isBusyLocked(lane)) return false
            lane.turnTaken = true
            publishLocked(lane)
        }
        return true
    }

    /** 放弃占到的位（消息没能入队）。 */
    fun release(companionId: Long) = finishTurn(lane(companionId))

    /** 已占位的用户文字消息（已存库，[messageId] 是它在库里的编号）入队。 */
    fun submitText(companionId: Long, messageId: Long) = submit(lane(companionId), Item.Text(messageId))

    /** 已占位的用户图片消息（已存库）入队。 */
    fun submitImage(companionId: Long, imagePath: String) = submit(lane(companionId), Item.Image(imagePath))

    /** 重新生成。忙着时什么也不做（界面上这时打不开菜单）。 */
    fun submitRegenerate(companionId: Long, target: ChatMessage) {
        if (reserve(companionId)) submit(lane(companionId), Item.Regenerate(target))
    }

    /** 编辑自己的消息并重新回复。忙着时返回 false。 */
    fun submitEdit(companionId: Long, target: ChatMessage, newText: String): Boolean {
        if (!reserve(companionId)) return false
        submit(lane(companionId), Item.Edit(target, newText))
        return true
    }

    /** 撤回了这一轮：登记着还没发的追问作废。 */
    fun cancelFollowUp(companionId: Long) {
        lane(companionId).followUp = null
    }

    fun setTyping(companionId: Long, typing: Boolean) {
        val lane = lane(companionId)
        synchronized(lane.lock) {
            lane.typing = typing
            publishLocked(lane)
        }
    }

    fun setQueued(companionId: Long, queued: Boolean) {
        val lane = lane(companionId)
        synchronized(lane.lock) {
            lane.queued = queued
            publishLocked(lane)
        }
    }

    /**
     * 登记一条追问：当前回合结束后等 [delayMs]，期间来了新消息就作废，否则执行 [block]。
     * 只在回合里面调用（回复落地时）；每个回合开始时旧的登记会被清掉。
     */
    fun scheduleFollowUp(companionId: Long, delayMs: Long, block: suspend () -> Unit) {
        lane(companionId).followUp = FollowUp(delayMs, block)
    }

    // ── 队伍内部 ──

    private fun submit(lane: Lane, item: Item) {
        if (!lane.channel.trySend(item).isSuccess) finishTurn(lane)
    }

    private fun isBusyLocked(lane: Lane): Boolean =
        lane.turnTaken || lane.followUpRunning || lane.companionId in BackgroundGeneration.state.value

    private fun publishLocked(lane: Lane) {
        // null = 没有后台主动消息；true = 在排队；false = 正在生成
        val background = BackgroundGeneration.state.value[lane.companionId]
        lane.state.value = LaneState(
            typing = lane.typing || background == false,
            queued = lane.queued || background == true,
            busy = isBusyLocked(lane)
        )
    }

    private fun runLane(lane: Lane) {
        scope.launch {
            log("队伍启动 companion=${lane.companionId}")
            while (true) {
                try {
                    when (val item = nextItem(lane)) {
                        is Item.Text -> runTurn(lane) { it.replyToText(item.messageId) }
                        is Item.Image -> runTurn(lane) { it.replyToImage(item.path) }
                        is Item.Regenerate -> runTurn(lane) { it.regenerate(item.target) }
                        is Item.Edit -> runTurn(lane) { it.editAndReply(item.target, item.newText) }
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
                if (lane.followUp !== followUp) return lane.channel.receive() // 被撤回作废了
                val next = lane.channel.tryReceive()
                if (next.isSuccess) {
                    lane.followUp = null
                    log("追问作废（来了新消息） companion=${lane.companionId}")
                    return next.getOrThrow()
                }
                delay(ChatConstants.REPLY_QUEUE_POLL_INTERVAL_MS)
            }
            if (lane.followUp === followUp) {
                lane.followUp = null
                runFollowUp(lane, followUp)
            }
        }
        return lane.channel.receive()
    }

    private suspend fun runFollowUp(lane: Lane, followUp: FollowUp) {
        synchronized(lane.lock) {
            // 用户刚点了发送（已占位、还没入队）：追问作废
            if (lane.turnTaken) return
            lane.followUpRunning = true
            lane.typing = true
            publishLocked(lane)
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
                lane.typing = false
                publishLocked(lane)
            }
        }
    }

    /** 跑一个回合。不管成功失败，都把这个回合的状态收尾、把位让出来。 */
    private suspend fun runTurn(lane: Lane, body: suspend (Worker) -> Unit) {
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
            finishTurn(lane)
        }
    }

    private fun finishTurn(lane: Lane) {
        synchronized(lane.lock) {
            lane.turnTaken = false
            lane.typing = false
            lane.queued = false
            publishLocked(lane)
        }
    }
}
