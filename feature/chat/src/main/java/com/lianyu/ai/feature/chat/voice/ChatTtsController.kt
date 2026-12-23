package com.lianyu.ai.feature.chat.voice

import android.media.MediaMetadataRetriever
import com.lianyu.ai.common.SecureLog
import com.lianyu.ai.network.tts.ChatTtsConfig
import com.lianyu.ai.network.tts.ChatTtsMode
import com.lianyu.ai.network.tts.TtsProvider
import com.lianyu.ai.network.tts.TtsService
import com.lianyu.ai.network.tts.TtsTextCleaner
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** 当前角色单独设置的语音参数；某项为 null 表示沿用全局设置。 */
data class CompanionVoiceOverride(
    /** 本地 VITS 的音色编号 */
    val sid: Int? = null,
    /** 语速 */
    val speed: Float? = null,
    /** Breeze 音色库里另选的音色；null = 跟随语音页选定的 */
    val breezeVoiceId: String? = null
)

/**
 * 聊天页语音回复控制器。
 * 唯一职责：把一段文本合成语音文件，返回 (文件路径, 时长秒)，
 * 由 [VoiceSynthQueue] 排队调用，成功后写成 ChatMessage(type=VOICE)，复用 VoiceMessageBubble 渲染。
 */
class ChatTtsController(
    private val ttsService: TtsService,
    private val configProvider: () -> ChatTtsConfig,
    private val voiceOverrideProvider: suspend () -> CompanionVoiceOverride = { CompanionVoiceOverride() }
) {
    /** 是否开启语音回复模式 */
    fun isVoiceReplyEnabled(): Boolean = configProvider().mode == ChatTtsMode.VOICE_BAR

    /**
     * 这段文字清洗后还有没有可朗读的内容。纯动作描写、纯表情之类清洗后为空，
     * 本来就没有东西可合成，不算合成失败。
     */
    fun hasSpeakableText(text: String): Boolean =
        TtsTextCleaner.clean(text, configProvider().skipParentheses).isNotBlank()

    /**
     * 是否正在用 Breeze 语音回复（语音回复已开启，且语音引擎是 Breeze）。
     * Breeze 每次合成都有约 17 秒固定开销，逐句合成太亏，所以这时整条回复合并成一个气泡、只合成一次。
     */
    fun isBreezeVoiceReply(): Boolean =
        isVoiceReplyEnabled() && ttsService.getCurrentProvider() == TtsProvider.BREEZE

    /**
     * 当前语音引擎合成这段文字最多允许多久（从真正开始合成算起）。
     * Breeze（3B 参数）在手机上很慢，合成时间跟字数成正比，而且重启 App 后第一条还要先加载模型，
     * 所以按字数算（见 [breezeSynthTimeoutMs]）；其它引擎在 LLM 同时推理（如摘要）时也可能很慢，10 秒太短 → 60 秒。
     */
    fun synthTimeoutMs(textLength: Int): Long =
        if (ttsService.getCurrentProvider() == TtsProvider.BREEZE) breezeSynthTimeoutMs(textLength) else LOCAL_SYNTH_TIMEOUT_MS

    /**
     * 合成一段语音回复。同一时间只合成一条（共用一把引擎锁，聊天语音和详情页"试听"互相排队）。
     * @param sidOverride 指定本地音色编号（如详情页"试听"）；null = 用角色设置/全局设置
     * @param speedOverride 指定语速；null = 用角色设置/全局设置
     * @param beforeSynthesize 拿到引擎锁后、真正开始合成前调用；返回 false 表示这次合成已经没人要了，直接放弃
     * @return (音频文件路径, 实际时长秒) 或 null（合成失败/超时/文本为空/被放弃）
     */
    suspend fun synthesizeVoiceReply(
        text: String,
        sidOverride: Int? = null,
        speedOverride: Float? = null,
        beforeSynthesize: () -> Boolean = { true }
    ): Pair<String, Int>? {
        val cfg = configProvider()
        val companion = runCatching { voiceOverrideProvider() }.getOrDefault(CompanionVoiceOverride())
        val sid = sidOverride ?: companion.sid
        val speed = speedOverride ?: companion.speed
        val cleaned = TtsTextCleaner.clean(text, cfg.skipParentheses)
        if (cleaned.isBlank()) return null

        val path = try {
            // 串行：超时只从轮到自己、真正开始合成时算起
            val timeoutMs = synthTimeoutMs(cleaned.length)
            synthMutex.withLock {
                if (!beforeSynthesize()) return@withLock null
                withTimeoutOrNull(timeoutMs) {
                    ttsService.synthesize(cleaned, null, speed, sid, companion.breezeVoiceId)
                }
            }
        } catch (e: Exception) {
            SecureLog.e("ChatTtsController", "synthesizeVoiceReply failed", e)
            null
        } ?: return null

        val file = File(path)
        if (!file.exists()) return null

        val durationSec = measureDurationSeconds(path)
        return path to durationSec
    }

    private fun measureDurationSeconds(path: String): Int {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            (ms / 1000).toInt().coerceAtLeast(1)
        } catch (e: Exception) {
            SecureLog.w("ChatTtsController", "measureDurationSeconds failed: ${e.message}")
            1
        } finally {
            retriever.release()
        }
    }

    private companion object {
        val synthMutex = Mutex()
        const val LOCAL_SYNTH_TIMEOUT_MS = 60_000L
    }
}

private const val BREEZE_SYNTH_BASE_TIMEOUT_MS = 60_000L
private const val BREEZE_SYNTH_PER_CHAR_TIMEOUT_MS = 9_000L
private const val BREEZE_SYNTH_MAX_TIMEOUT_MS = 900_000L

/**
 * Breeze 合成一段文字的超时：基础 60 秒 + 每个字 9 秒，封顶 15 分钟。
 * 实测这台手机上每个字约 2~8 秒（慢的时候 76 字要 10 分钟），固定 240 秒会让长一点的文字必定失败，
 * 而放弃之后原生合成还会白算到结束、一直占着引擎。
 */
internal fun breezeSynthTimeoutMs(textLength: Int): Long =
    (BREEZE_SYNTH_BASE_TIMEOUT_MS + BREEZE_SYNTH_PER_CHAR_TIMEOUT_MS * textLength.coerceAtLeast(0))
        .coerceAtMost(BREEZE_SYNTH_MAX_TIMEOUT_MS)
