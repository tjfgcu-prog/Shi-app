package com.lianyu.ai.feature.chat.voice

import android.content.Context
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

/**
 * 聊天页语音回复控制器。
 * 唯一职责：把一段文本合成语音文件，返回 (文件路径, 时长秒)，
 * 由 [VoiceSynthQueue] 排队调用，成功后写成 ChatMessage(type=VOICE)，复用 VoiceMessageBubble 渲染。
 */
class ChatTtsController(
    private val context: Context,
    private val ttsService: TtsService,
    private val configProvider: () -> ChatTtsConfig,
    /** 当前角色单独设置的 (音色编号, 语速)；null 表示沿用全局设置 */
    private val voiceOverrideProvider: suspend () -> Pair<Int?, Float?> = { null to null }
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
     * 当前语音引擎一条语音最多允许合成多久（从真正开始合成算起）。
     * Breeze（3B 参数）在手机上很慢，而且重启 App 后第一条还要先加载模型，给足时间；
     * 其它引擎在 LLM 同时推理（如摘要）时也可能很慢，10 秒太短 → 60 秒。
     */
    fun synthTimeoutMs(): Long =
        if (ttsService.getCurrentProvider() == TtsProvider.BREEZE) BREEZE_SYNTH_TIMEOUT_MS else LOCAL_SYNTH_TIMEOUT_MS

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
        val (companionSid, companionSpeed) = runCatching { voiceOverrideProvider() }.getOrDefault(null to null)
        val sid = sidOverride ?: companionSid
        val speed = speedOverride ?: companionSpeed
        val cleaned = TtsTextCleaner.clean(text, cfg.skipParentheses)
        if (cleaned.isBlank()) return null

        val path = try {
            // 串行：超时只从轮到自己、真正开始合成时算起
            val timeoutMs = synthTimeoutMs()
            synthMutex.withLock {
                if (!beforeSynthesize()) return@withLock null
                withTimeoutOrNull(timeoutMs) { ttsService.synthesize(cleaned, null, speed, sid) }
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
        const val BREEZE_SYNTH_TIMEOUT_MS = 240_000L
    }
}
