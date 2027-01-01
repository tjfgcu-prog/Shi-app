package com.lianyu.ai.feature.chat.voice

import android.media.MediaMetadataRetriever
import com.lianyu.ai.common.SecureLog
import com.lianyu.ai.network.tts.ChatTtsConfig
import com.lianyu.ai.network.tts.ChatTtsMode
import com.lianyu.ai.network.tts.TtsProvider
import com.lianyu.ai.network.tts.TtsService
import com.lianyu.ai.network.tts.TtsTextCleaner
import kotlinx.coroutines.CancellationException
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

    /** 当前是云端语音：不占手机算力，合成时不用等本地文字。 */
    val isCloudVoice: Boolean get() = ttsService.getCurrentProvider() == TtsProvider.CLOUD

    /** 当前是 Breeze、却没有选定任何自添加的音色：不出语音，只显示文字。 */
    suspend fun missingVoice(): Boolean {
        val companion = runCatching { voiceOverrideProvider() }.getOrDefault(CompanionVoiceOverride())
        return ttsService.missingVoice(companion.breezeVoiceId)
    }

    /**
     * 合成一段语音回复。同一时间只合成一条（[TtsService] 里排队，聊天语音和"试听"互相排）；正常不限时。
     * @param sidOverride 指定本地音色编号（如详情页"试听"）；null = 用角色设置/全局设置
     * @param speedOverride 指定语速；null = 用角色设置/全局设置
     * @return (音频文件路径, 实际时长秒) 或 null（合成失败/引擎卡死/文本为空）
     */
    suspend fun synthesizeVoiceReply(
        text: String,
        sidOverride: Int? = null,
        speedOverride: Float? = null
    ): Pair<String, Int>? {
        val cfg = configProvider()
        val companion = runCatching { voiceOverrideProvider() }.getOrDefault(CompanionVoiceOverride())
        val sid = sidOverride ?: companion.sid
        val speed = speedOverride ?: companion.speed
        val cleaned = TtsTextCleaner.clean(text, cfg.skipParentheses)
        if (cleaned.isBlank()) return null

        val path = try {
            ttsService.synthesize(cleaned, null, speed, sid, companion.breezeVoiceId)
        } catch (e: CancellationException) {
            throw e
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
}
