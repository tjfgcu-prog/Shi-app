package com.lianyu.ai.feature.summary

import android.content.Context
import android.util.Log
import com.lianyu.ai.common.AppLog
import com.lianyu.ai.common.AppSettingsStore
import com.lianyu.ai.common.LocalModelQueue
import com.lianyu.ai.common.TimeoutBudgets
import com.lianyu.ai.domain.AiServiceProvider
import com.lianyu.ai.domain.LocalModelProvider
import com.lianyu.ai.domain.LocalModelStatus
import com.lianyu.ai.domain.ServiceRegistry
import com.lianyu.ai.domain.SummaryProvider
import com.lianyu.ai.domain.SummaryRound
import com.lianyu.ai.domain.SummaryScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * 摘要管理器：单聊每个角色一份、群聊每个群一份，滚动摘要。
 *
 * 每 5 轮就把「旧摘要 + 新轮次」合成新摘要（单聊在第 6 轮开始时摘前 5 轮，群聊记满 5 轮就摘）。用哪个模型严格跟随全局模式：
 * 云端模式后台并行（不让用户等，最多 1000 字）；本地模式进 [LocalModelQueue]，优先于文字生成（最多 400 字）。
 * 单聊写成角色第一人称的回忆。
 * 摘要有自己的超时，超时或失败就放弃、沿用旧摘要，5 分钟后才会再试，不会卡住聊天。
 */
class SummaryManager(private val context: Context) : SummaryProvider {

    companion object {
        private const val TAG = "SummaryManager"
        private const val EVERY_TURNS = 5
        private const val PENDING_MAX = 30
        private const val MAX_CHARS_CLOUD = 1000
        private const val MAX_CHARS_LOCAL = 400
        private const val RETRY_COOLDOWN_MS = 5L * 60 * 1000
        private const val GROUP_SYSTEM = "你是对话记录员，只输出摘要正文，不要解释。"
        private const val MEMORY_SYSTEM = "只输出回忆正文，不要解释。"
        private val BAD_MARKERS = listOf("揭示", "暗示", "探索", "还没解决", "第三人称")

        /** 送去摘要的每段文字的截取长度：本地模型上下文有限，云端放宽。 */
        private const val LOCAL_USER_CHARS = 150
        private const val LOCAL_REPLY_CHARS = 200
        private const val CLOUD_USER_CHARS = 500
        private const val CLOUD_REPLY_CHARS = 1000

        /** 补充说明最多带多少字进回忆提示词（只为认称呼）。 */
        private const val USER_NOTE_CHARS = 200

        /** 本地摘要：给提示词模板、示例和回复留出的字数（字数当 token 估），以及待摘要轮次至少给的预算。 */
        private const val SUMMARY_LOCAL_RESERVE = 1200
        private const val MIN_TURNS_BUDGET = 400
    }

    private val store = SummaryStore(context)
    private val settings = AppSettingsStore(context)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val cache = ConcurrentHashMap<String, SummaryState>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** 正在排队或生成摘要的 key（同一个角色/群不并发摘要）。 */
    private val summarizing = ConcurrentHashMap.newKeySet<String>()

    /** 摘要失败后的冷却截止时间。 */
    private val retryAt = ConcurrentHashMap<String, Long>()

    // dbg：只写状态、数量，不带聊天/摘要内容；dbgContent：带摘要原文等内容，只有 debug 包记录。
    private fun dbg(msg: String) = AppLog.diag(TAG, msg)
    private fun dbgContent(msg: String) = AppLog.d(TAG, msg)
    private fun logE(msg: String, t: Throwable) {
        Log.e(TAG, msg, t)
        dbg("ERROR $msg: ${t.javaClass.simpleName}")
        dbgContent("ERROR $msg 详情: ${t.message}")
    }

    private fun keyOf(scope: SummaryScope, id: Long) = "${scope.name}:$id"
    private fun lockOf(key: String): Mutex = locks.getOrPut(key) { Mutex() }

    private fun load(scope: SummaryScope, id: Long): SummaryState? {
        val key = keyOf(scope, id)
        return cache[key] ?: store.load(scope, id)?.also { cache[key] = it }
    }

    private fun put(scope: SummaryScope, id: Long, state: SummaryState) {
        cache[keyOf(scope, id)] = state
        store.save(scope, id, state)
    }

    override suspend fun getSummaryContext(scope: SummaryScope, id: Long): String =
        withContext(Dispatchers.IO) {
            val summary = load(scope, id)?.summary.orEmpty()
            when {
                summary.isBlank() -> ""
                scope == SummaryScope.GROUP -> "【摘要】\n$summary"
                else -> "【我的回忆】\n$summary"
            }
        }

    override suspend fun getSummary(scope: SummaryScope, id: Long): String =
        withContext(Dispatchers.IO) { load(scope, id)?.summary.orEmpty() }

    override suspend fun setSummary(scope: SummaryScope, id: Long, summary: String) {
        runCatching {
            lockOf(keyOf(scope, id)).withLock {
                withContext(Dispatchers.IO) {
                    val old = load(scope, id) ?: SummaryState()
                    put(scope, id, old.copy(summary = summary.trim()))
                }
            }
        }.onFailure { logE("修改摘要失败", it) }
    }

    override suspend fun clear(scope: SummaryScope, id: Long) {
        runCatching {
            val key = keyOf(scope, id)
            lockOf(key).withLock {
                cache.remove(key)
                retryAt.remove(key)
                withContext(Dispatchers.IO) { store.delete(scope, id) }
            }
        }.onFailure { logE("清除摘要失败", it) }
    }

    override suspend fun restart(companionId: Long) {
        runCatching {
            val key = keyOf(SummaryScope.COMPANION, companionId)
            lockOf(key).withLock {
                retryAt.remove(key)
                withContext(Dispatchers.IO) {
                    put(SummaryScope.COMPANION, companionId, SummaryState(coveredUntil = System.currentTimeMillis()))
                }
            }
        }.onFailure { logE("重置摘要失败", it) }
    }

    override suspend fun getCoveredUntil(companionId: Long): Long =
        withContext(Dispatchers.IO) { load(SummaryScope.COMPANION, companionId)?.coveredUntil ?: 0L }

    /** 一轮对话拼成送去摘要的文本；没有内容的回复不写。 */
    private fun formatTurn(userText: String, replies: List<Pair<String, String>>, local: Boolean): String {
        val userMax = if (local) LOCAL_USER_CHARS else CLOUD_USER_CHARS
        val replyMax = if (local) LOCAL_REPLY_CHARS else CLOUD_REPLY_CHARS
        return buildString {
            append("用户：").append(userText.take(userMax))
            replies.filter { it.second.isNotBlank() }.forEach { (name, text) ->
                append('\n').append(name).append('：').append(text.take(replyMax))
            }
        }
    }

    override suspend fun recordGroupTurn(groupId: Long, userText: String, replies: List<Pair<String, String>>) {
        runCatching {
            val scope = SummaryScope.GROUP
            val local = settings.getAiModeLocal()
            val turn = formatTurn(userText, replies, local)
            val shouldSummarize = lockOf(keyOf(scope, groupId)).withLock {
                withContext(Dispatchers.IO) {
                    val old = load(scope, groupId) ?: SummaryState()
                    val next = old.copy(pendingTurns = (old.pendingTurns + turn).takeLast(PENDING_MAX))
                    put(scope, groupId, next)
                    dbg("[摘要] 记录一轮 ${keyOf(scope, groupId)} 待摘要=${next.pendingTurns.size}/$EVERY_TURNS")
                    next.pendingTurns.size >= EVERY_TURNS
                }
            }
            if (shouldSummarize) {
                launchSummary(scope, groupId, null, local, source = { it.pendingTurns }) { current, batch, summary ->
                    // 摘要期间如果被清空/重新开始，待摘要轮次已变，丢弃这份过期摘要
                    if (current.pendingTurns.take(batch.size) != batch) null
                    else current.copy(summary = summary, pendingTurns = current.pendingTurns.drop(batch.size))
                }
            }
        }.onFailure { logE("记录摘要轮次失败", it) }
    }

    override suspend fun summarizeRounds(
        companionId: Long,
        ownerName: String,
        userName: String,
        userNote: String,
        rounds: List<SummaryRound>,
        since: Long,
        until: Long
    ) {
        if (rounds.size < EVERY_TURNS) return
        runCatching {
            val scope = SummaryScope.COMPANION
            val local = settings.getAiModeLocal()
            val turns = rounds.takeLast(PENDING_MAX).map { formatTurn(it.userText, listOf(ownerName to it.replyText), local) }
            // 先让状态文件存在：摘要期间聊天记录被清空会删掉它，过期结果就能认出来丢弃
            lockOf(keyOf(scope, companionId)).withLock {
                withContext(Dispatchers.IO) {
                    if (load(scope, companionId) == null) put(scope, companionId, SummaryState())
                }
            }
            val speaker = Speaker(ownerName, userName.trim().ifBlank { "对方" }, userNote.trim().take(USER_NOTE_CHARS))
            launchSummary(scope, companionId, speaker, local, source = { turns }) { current, _, summary ->
                // 覆盖时间变过（这批已经被别的一次摘过，或摘要被重置），丢弃
                if (current.coveredUntil != since) null else current.copy(summary = summary, coveredUntil = until)
            }
        }.onFailure { logE("单聊摘要失败", it) }
    }

    /** 单聊回忆里"我"是谁、怎么称呼对方；群聊摘要传 null。 */
    private class Speaker(val owner: String, val userName: String, val userNote: String)

    /** 触发一次摘要。本地模式进本地模型队列，排在所有文字生成前面。 */
    private fun launchSummary(
        scope: SummaryScope,
        id: Long,
        speaker: Speaker?,
        local: Boolean,
        source: (SummaryState) -> List<String>,
        commit: (current: SummaryState, batch: List<String>, summary: String) -> SummaryState?
    ) {
        val key = keyOf(scope, id)
        if (System.currentTimeMillis() < (retryAt[key] ?: 0L)) {
            dbg("[摘要] 冷却中，跳过 $key")
            return
        }
        if (!summarizing.add(key)) {
            dbg("[摘要] 已有摘要在进行，跳过 $key")
            return
        }
        ioScope.launch {
            try {
                if (local) {
                    LocalModelQueue.withTurn(
                        LocalModelQueue.Priority.SUMMARY,
                        pendingSummary = LocalModelQueue.summaryKey(scope == SummaryScope.GROUP, id)
                    ) {
                        ServiceRegistry.get(LocalModelProvider::class.java)?.awaitIdle()
                        summarize(scope, id, speaker, key, true, source, commit)
                    }
                } else {
                    summarize(scope, id, speaker, key, false, source, commit)
                }
            } catch (e: Exception) {
                logE("摘要异常 $key", e)
            } finally {
                summarizing.remove(key)
            }
        }
    }

    /** 本地模型当前加载的上下文长度（token）；读不到时按最小的 4K 算。 */
    private fun localContextLength(model: LocalModelProvider): Int = when (val st = model.getStatus()) {
        is LocalModelStatus.Loaded -> st.contextLength
        is LocalModelStatus.Generating -> st.contextLength
        else -> 4096
    }

    private fun buildPrompt(
        speaker: Speaker?,
        oldSummary: String,
        batch: List<String>,
        maxChars: Int
    ): String = buildString {
        if (speaker == null) {
            appendLine("把新对话并入旧摘要，写出更新后的摘要。只记录发生了什么：谁说了什么、做了什么、约定了什么。")
            appendLine("不要评价，不要分析，不要猜测心理，${maxChars}字以内。")
            appendLine("不要照抄原话，不要使用引号，用自己的话概括。")
            appendLine()
            appendLine("示例：")
            appendLine("旧摘要：（无）")
            appendLine("新对话：")
            appendLine("用户：我今天考试没考好。")
            appendLine("小林：别难过，晚上我们一起吃饭吧。")
            appendLine("小周：我也去！")
            appendLine("更新后的摘要：用户说自己今天考试没考好，小林安慰了用户并约晚上一起吃饭，小周也说要去。")
            appendLine()
            appendLine("旧摘要：${oldSummary.ifBlank { "（无）" }}")
            appendLine("新对话：")
            batch.forEach { appendLine(it) }
            append("更新后的摘要：")
        } else {
            val me = speaker.owner
            val you = speaker.userName
            appendLine("你是$me。把新对话并入旧回忆，用第一人称「我」写一段简洁的回忆。")
            appendLine("只写发生过的事，可以带一点自己当时的心情；不要编造，不要分析或猜测对方的心理。")
            if (speaker.userNote.isBlank()) {
                appendLine("称呼对方为「$you」。")
            } else {
                appendLine("对方的补充说明：${speaker.userNote}")
                appendLine("如果补充说明里写了你怎么称呼对方，就用那个称呼；没写就称呼「$you」。")
            }
            appendLine("${maxChars}字以内。不要照抄原话，不要使用引号。")
            appendLine()
            appendLine("示例：")
            appendLine("旧回忆：（无）")
            appendLine("新对话：")
            appendLine("用户：我今天考试没考好。")
            appendLine("$me：别难过，我陪你。")
            appendLine("更新后的回忆：${you}说今天考试没考好，我有点心疼，安慰了${you}，说会陪着。")
            appendLine()
            appendLine("旧回忆：${oldSummary.ifBlank { "（无）" }}")
            appendLine("新对话：")
            batch.forEach { appendLine(it) }
            append("更新后的回忆：")
        }
    }

    /**
     * 用本地模型生成，带"停止等待"的超时。
     * 超时只是不再等：原生推理没法在中途安全打断，让它自己跑完（期间本地模型的互斥锁一直被占着，
     * 不会有两条生成同时进原生层）。
     */
    private suspend fun generateLocalWaiting(local: LocalModelProvider, prompt: String, system: String): String? {
        val job = ioScope.async { local.generateResponse(prompt, system) }
        return withTimeoutOrNull(TimeoutBudgets.SUMMARY_LOCAL_MS) { job.await() }
    }

    private suspend fun summarize(
        scope: SummaryScope,
        id: Long,
        speaker: Speaker?,
        key: String,
        local: Boolean,
        source: (SummaryState) -> List<String>,
        commit: (current: SummaryState, batch: List<String>, summary: String) -> SummaryState?
    ) {
        val snapshot = load(scope, id) ?: return
        val batch = source(snapshot)
        if (batch.isEmpty()) return

        val maxChars = if (local) MAX_CHARS_LOCAL else MAX_CHARS_CLOUD
        val localModel = if (local) ServiceRegistry.get(LocalModelProvider::class.java)?.takeIf { it.isAvailable() } else null
        if (local && localModel == null) {
            dbg("[摘要] 本地模式但本地模型未启用，这次不做摘要 $key")
            return
        }
        // 本地：按上下文长度挑最近的几轮（给回复、提示词模板和旧摘要留出空间）；云端不限
        val turnsForPrompt = if (localModel != null) {
            val budget = localContextLength(localModel) - SUMMARY_LOCAL_RESERVE - snapshot.summary.length
            selectRecentTurns(batch, budget.coerceAtLeast(MIN_TURNS_BUDGET))
        } else batch
        val prompt = buildPrompt(speaker, snapshot.summary, turnsForPrompt, maxChars)
        dbg("[摘要] 开始 $key 待摘要=${batch.size}轮 送入=${turnsForPrompt.size}轮 提示词=${prompt.length}字 上限=${maxChars}字 通道=${if (local) "本地模型" else "云端API"}")

        val raw = runCatching {
            if (localModel != null) {
                generateLocalWaiting(localModel, prompt, if (speaker == null) GROUP_SYSTEM else MEMORY_SYSTEM)
            } else {
                val api = ServiceRegistry.get(AiServiceProvider::class.java)
                withTimeoutOrNull(TimeoutBudgets.SUMMARY_API_MS) { api?.callSummary(prompt) }
            }
        }.onFailure { logE("[摘要] 调用异常", it) }.getOrNull()
        if (raw == null) dbg("[摘要] 无返回（超时、异常或接口不可用）")

        var text = raw.orEmpty()
            .replace(Regex("(?is)<think[^>]*>[\\s\\S]*?</think\\s*>"), "")
            .trim()
            .removePrefix("更新后的摘要：").removePrefix("更新后的摘要:")
            .removePrefix("更新后的回忆：").removePrefix("更新后的回忆:")
            .replace(Regex("[\"“”]"), "")
            .substringBefore("新对话").substringBefore("旧摘要").substringBefore("旧回忆")
        // 本地小模型常在摘要后接着胡写，遇到空行就截断；云端摘要较长，允许分段，只把连续空行并成换行
        text = if (local) text.substringBefore("\n\n") else text.replace(Regex("\\n{2,}"), "\n")
        val cleaned = text.trim().take(maxChars)

        val badMarker = BAD_MARKERS.firstOrNull { cleaned.contains(it) }
        if (cleaned.length < 20 || badMarker != null) {
            retryAt[key] = System.currentTimeMillis() + RETRY_COOLDOWN_MS
            val why = if (cleaned.length < 20) "过短(${cleaned.length}字)" else "含禁用词「$badMarker」"
            dbg("[摘要] 被拒绝：$why，冷却5分钟，沿用旧摘要 $key")
            dbgContent("[摘要] 被拒绝的原始输出=${raw.orEmpty().take(300)}")
            return
        }

        lockOf(key).withLock {
            withContext(Dispatchers.IO) {
                val current = load(scope, id) ?: return@withContext
                val next = commit(current, batch, cleaned)
                if (next == null) {
                    dbg("[摘要] 丢弃：摘要期间对话已被清空或变化 $key")
                    return@withContext
                }
                put(scope, id, next)
                dbg("[摘要] 已保存 ${cleaned.length}字，本次并入=${batch.size}轮 $key")
                dbgContent("[摘要] 摘要内容：$cleaned")
            }
        }
    }
}
