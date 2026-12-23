package com.lianyu.ai.network.tts

import android.content.Context
import com.lianyu.ai.common.SecureLog
import com.lianyu.ai.common.VoiceWaveform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 本地 Breeze TTS Provider（CrispASR + GGUF）。
 *
 * 流程：引擎已加载 → [CrispAsrTtsEngine.synthesize] 得到 PCM → [AudioPostProcess] 去静音/统一响度
 * → [LocalTtsWavWriter] 写 WAV。后面的流程和 [SherpaLocalTtsProvider] 一致，聊天页无需任何改动。
 *
 * 文字超过 [TtsTextSplitter.BREEZE_MAX_CHARS] 字时先切成几段，各段依次合成（整个过程只占一次引擎锁），
 * 每段各自后处理后首尾相接，仍写成一个 WAV——聊天里的长气泡手动重试、编辑后重新合成都靠这个。
 *
 * 暂不支持：语速覆盖（Breeze 没有语速参数）、sid 音色（单音色）。
 */
class CrispAsrTtsProvider : TtsProviderInterface {

    override suspend fun synthesize(context: Context, text: String, voiceId: String?): String? =
        synthesize(context, text, voiceId, null)

    override suspend fun synthesize(
        context: Context,
        text: String,
        voiceId: String?,
        speedOverride: Float?
    ): String? = withContext(Dispatchers.IO) {
        try {
            // 没加载就自动加载（重启 App 后不用再手动开开关）；文件没导入或加载失败才放弃
            if (!CrispAsrTtsEngine.ensureLoaded(context)) {
                lastError = CrispAsrTtsEngine.state.value.error
                    ?: "Breeze 模型文件还没导入完整，请到语音设置 → Breeze 里导入模型和 codec"
                SecureLog.w(TAG, lastError ?: "")
                return@withContext null
            }
            val startedAt = System.currentTimeMillis()
            val pieces = TtsTextSplitter.split(text, TtsTextSplitter.BREEZE_MAX_CHARS)
            // voiceId = 角色另选的音色库编号，null = 跟随语音页选定的
            val (pcmPieces, sampleRate) = CrispAsrTtsEngine.synthesize(context, pieces, voiceId)
            val cost = System.currentTimeMillis() - startedAt

            // 每段各自去静音、统一响度（头尾各留一点空白，接起来自然有停顿），再首尾相接
            val processed = if (pcmPieces.size == 1) {
                AudioPostProcess.process(pcmPieces[0], sampleRate)
            } else {
                pcmPieces.map { AudioPostProcess.process(it, sampleRate) }.reduce { acc, piece -> acc + piece }
            }
            val outputFile = VoiceAudioStore.newFile(context, "breeze", "wav")
            LocalTtsWavWriter.writePcmToWav(processed, sampleRate, outputFile)
            VoiceWaveform.write(outputFile.absolutePath, VoiceWaveform.fromSamples(processed))
            VoiceAudioStore.trim(context)

            SecureLog.i(
                TAG,
                "Breeze 合成成功 字数=${text.length} 段数=${pieces.size} 时长=${"%.2f".format(processed.size / sampleRate.toFloat())}s 耗时=${cost}ms"
            )
            lastError = null
            outputFile.absolutePath
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            lastError = e.message ?: e.javaClass.simpleName
            SecureLog.e(TAG, "Breeze 合成失败", e)
            null
        }
    }

    override fun getVoices(): List<TtsVoice> =
        listOf(TtsVoice("breeze_default", "Breeze 默认音色", "自定义", "Breeze TTS 2"))

    override suspend fun testConnection(): Boolean = CrispAsrTtsEngine.isLoaded()

    companion object {
        private const val TAG = "CrispAsrTts"

        /** 最近一次合成失败的原因，供设置页"试听"展示 */
        @Volatile
        var lastError: String? = null
            private set
    }
}
