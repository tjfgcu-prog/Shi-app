package com.lianyu.ai.feature.localmodel

import android.content.Context
import com.lianyu.ai.domain.LocalModelProvider
import com.lianyu.ai.domain.LocalModelResult
import com.lianyu.ai.domain.LocalModelStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale


class LocalModelProviderImpl(context: Context) : LocalModelProvider {

    private val appContext = context.applicationContext

    private val ggufPrefs by lazy {
        appContext.getSharedPreferences("gguf_model_prefs", Context.MODE_PRIVATE)
    }
    private val ggufModel by lazy { GgufLocalModel(appContext) }

    // 加载、卸载、测试都放在自己的作用域里执行：
    // 即使设置页被关掉（调用方被取消），也要完整做完，状态不会停在半截。
    private val providerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun isGgufEnabled(): Boolean =
        ggufPrefs.getBoolean("gguf_enabled", false) &&
            !ggufPrefs.getString("gguf_file_uri", null).isNullOrBlank()

    /** 开关的唯一写入口：开 = 模型已加载成功，关 = 未加载/已卸载/加载失败。 */
    private fun setEnabled(enabled: Boolean) {
        ggufPrefs.edit().putBoolean("gguf_enabled", enabled).commit()
    }

    // [FIX 1/6] 读取设置里保存的上下文长度，没设置过就用 8192 兜底。
    private fun getContextLength(): Int =
        ggufPrefs.getInt("gguf_context_length", 8192)

    /**
     * 设置页「生成风格」里自定义的采样参数；没打开"自定义"返回 null（用库的默认值）。
     * 范围和设置页滑条一致，读出来再夹一次，防止异常值。
     */
    private fun getSampling(): LocalSampling? {
        if (!ggufPrefs.getBoolean("gguf_sampling_custom", false)) return null
        return LocalSampling(
            temperature = ggufPrefs.getFloat("gguf_temperature", 0.7f).coerceIn(0.1f, 1.5f),
            topP = ggufPrefs.getFloat("gguf_top_p", 0.9f).coerceIn(0.5f, 1.0f),
            repeatPenalty = ggufPrefs.getFloat("gguf_repeat_penalty", 1.1f).coerceIn(1.0f, 1.3f)
        )
    }

    override suspend fun isAvailable(): Boolean = isGgufEnabled()

    override suspend fun awaitIdle() = ggufModel.awaitIdle()

    override suspend fun generateResponse(prompt: String, context: String): String {
        val uri = ggufPrefs.getString("gguf_file_uri", null)
            ?: throw IllegalStateException("未选择 GGUF 模型文件")
        return ggufModel.generate(uri, context, prompt, getContextLength(), getSampling())
    }

    override fun getStatus(): LocalModelStatus = ggufModel.status

    override suspend fun loadModel(): LocalModelResult =
        providerScope.async { doLoadModel() }.await()

    private suspend fun doLoadModel(): LocalModelResult {
        val uri = ggufPrefs.getString("gguf_file_uri", null)
        if (uri.isNullOrBlank()) {
            setEnabled(false)
            return LocalModelResult(false, "未选择 GGUF 模型文件")
        }
        val startedAt = System.currentTimeMillis()
        return try {
            val didLoad = ggufModel.load(uri, getContextLength(), getSampling())
            val ms = System.currentTimeMillis() - startedAt
            setEnabled(true)
            // 只有真的执行了加载才记录，避免"已加载"时把真实耗时覆盖成 0
            if (didLoad) saveLoadRecord(true, ms, "")
            LocalModelResult(true, "加载完成")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val ms = System.currentTimeMillis() - startedAt
            val reason = e.message ?: "未知错误"
            setEnabled(false)
            saveLoadRecord(false, ms, reason)
            LocalModelResult(false, reason)
        }
    }

    override suspend fun unloadModel() {
        providerScope.async {
            // 先把开关置为关，聊天立刻不再使用本地模型；正在进行的这一条会等它结束再卸载
            setEnabled(false)
            ggufModel.unload()
        }.await()
    }

    override suspend fun testModel(): LocalModelResult =
        providerScope.async { doTestModel() }.await()

    private suspend fun doTestModel(): LocalModelResult {
        val loadResult = doLoadModel()
        if (!loadResult.success) return loadResult
        val uri = ggufPrefs.getString("gguf_file_uri", null)
            ?: return LocalModelResult(false, "未选择 GGUF 模型文件")
        val startedAt = System.currentTimeMillis()
        return try {
            val text = ggufModel.generate(uri, "", "请用一句话介绍你自己。", getContextLength(), getSampling())
            val ms = System.currentTimeMillis() - startedAt
            if (text.isBlank()) {
                LocalModelResult(false, "模型已加载，但没有生成任何内容")
            } else {
                LocalModelResult(true, "测试通过：生成 ${text.length} 字，用时 ${"%.1f".format(ms / 1000f)} 秒")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            LocalModelResult(false, e.message ?: "生成失败")
        }
    }

    override fun getLastLoadRecord(): String {
        val time = ggufPrefs.getLong("gguf_last_load_time", 0L)
        if (time == 0L) return ""
        val at = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(time))
        return if (ggufPrefs.getBoolean("gguf_last_load_ok", false)) {
            val sec = ggufPrefs.getLong("gguf_last_load_ms", 0L) / 1000f
            "上次加载：成功 · 用时 ${"%.1f".format(sec)} 秒 · $at"
        } else {
            val reason = ggufPrefs.getString("gguf_last_load_reason", "") ?: ""
            "上次加载：失败 · $reason · $at"
        }
    }

    private fun saveLoadRecord(ok: Boolean, ms: Long, reason: String) {
        ggufPrefs.edit()
            .putBoolean("gguf_last_load_ok", ok)
            .putLong("gguf_last_load_ms", ms)
            .putLong("gguf_last_load_time", System.currentTimeMillis())
            .putString("gguf_last_load_reason", reason)
            .apply()
    }

    override fun getModelName(): String = "GGUF (Custom)"
    override fun getModelVersion(): String = "custom"
}
