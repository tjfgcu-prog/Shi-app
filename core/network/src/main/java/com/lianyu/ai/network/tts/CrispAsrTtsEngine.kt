package com.lianyu.ai.network.tts

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.lianyu.ai.common.AppLog
import com.lianyu.ai.common.PerfPrefs
import com.lianyu.ai.common.SecureLog
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Breeze TTS 2（GGUF）本地合成引擎，基于 CrispASR（libcrispasr.so）。
 *
 * 文件：用户手动选 GGUF，复制进 `<filesDir>/models/tts/breeze/`：
 *   - breeze-model.gguf  Breeze TTS 2 主模型（如 breeze-tts-2-q8_0.gguf）
 *   - qwen3-tts-tokenizer-12hz.gguf  音频 codec（用官方文件名，CrispASR 会在模型旁边按这个名字自动找；必须用 F16 版）
 *   - voices/<编号>.wav  自定义音色的参考录音（可以有多段）；名字、文字稿和时长存在 SharedPreferences。
 *     语音设置页"选定"的那个是所有角色的默认音色，角色可以另选（见 [synthesize] 的 voiceId）。
 *     没有选定、角色也没另选时不合成（不用模型原声）。
 *
 * 加载：设置页开关打开 = 加载进内存；关闭 = 释放内存（不删文件）。
 * 加载状态不落盘：进程重启后回到"未加载"，之后第一次真正用到语音时会自动加载（见 [ensureLoaded]），
 * 和本地聊天模型"用到时自动加载"的行为一致。
 *
 * 复制 / 加载 / 删除都在引擎自己的协程里跑，退出设置页不会中断复制。
 */
object CrispAsrTtsEngine {

    private const val TAG = "CrispAsrTts"
    private const val PREFS = "breeze_tts"
    private const val COPY_BUFFER = 1024 * 1024
    private const val PROGRESS_STEP = 8L * 1024 * 1024

    private const val VOICE_DIR = "voices"
    private const val MAX_VOICE_BYTES = 30L * 1024 * 1024
    private const val MIN_VOICE_SECONDS = 2f
    private const val MAX_VOICE_SECONDS = 30f
    private const val PREF_VOICES = "voices_json"
    private const val PREF_SELECTED_VOICE = "selected_voice_id"

    // 旧版本只支持一个音色时用的文件名和键，只在 [migrateLegacyVoice] 里读
    private const val LEGACY_VOICE_FILE = "voice.wav"
    private const val LEGACY_PREF_VOICE_NAME = "voice_name"
    private const val LEGACY_PREF_VOICE_TEXT = "voice_text"
    private const val LEGACY_PREF_VOICE_SECONDS = "voice_seconds"
    private const val LEGACY_PREF_VOICE_CONSENT_AT = "voice_consent_at"

    enum class Kind(val fileName: String, val label: String, val prefKey: String) {
        MODEL("breeze-model.gguf", "模型文件", "model_name"),
        CODEC("qwen3-tts-tokenizer-12hz.gguf", "codec 文件", "codec_name")
    }

    /** 音色库里的一个自定义音色（参考录音在 `voices/<id>.wav`）。 */
    data class BreezeVoice(
        val id: String,
        val name: String,
        val seconds: Float,
        /** 参考录音的逐字文字稿 */
        val refText: String,
        /** 用户勾选"声音是本人的或已获同意"的时间 */
        val consentAt: Long
    )

    data class State(
        /** 已导入的模型文件原名；没有文件 = null */
        val modelName: String? = null,
        /** 已导入的 codec 文件原名；没有文件 = null */
        val codecName: String? = null,
        /** 正在复制的文件标签（"模型文件"/"codec 文件"）；不在复制 = null */
        val copyingLabel: String? = null,
        val copiedBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val loading: Boolean = false,
        val loaded: Boolean = false,
        /**
         * 正在合成语音（引擎锁被占着）。合成期间卸载、删除、换文件都要排队等它做完，
         * 设置页据此把这些控件置灰。合成超时被聊天放弃后，原生合成仍会继续算到结束，这个状态也会一直保持到真正结束。
         */
        val synthesizing: Boolean = false,
        val error: String? = null,
        /** 音色库 */
        val voices: List<BreezeVoice> = emptyList(),
        /** 语音设置页选定的音色（所有角色的默认）；没选定 = null */
        val selectedVoiceId: String? = null,
        /** CrispASR 识别出的后端名（如 breeze-tts-2），加载成功后显示，排查用 */
        val backend: String? = null
    ) {
        val filesReady: Boolean get() = modelName != null && codecName != null
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 保护 session：加载 / 卸载 / 合成 / 删除互斥（native 会话不是线程安全的） */
    private val mutex = Mutex()

    @Volatile private var api: CrispAsrNative? = null
    @Volatile private var session: Pointer? = null
    @Volatile private var sampleRate: Int = 24000
    /** 当前会话里设置着的自定义音色；null = 还没设（合成前一定会设上自添加的音色）。只在持有 [mutex] 时改。 */
    @Volatile private var appliedVoiceId: String? = null
    @Volatile private var nativeLogFile: File? = null
    @Volatile private var backendName: String? = null
    @Volatile private var loadNotes: String = ""

    fun isLoaded(): Boolean = session != null

    private fun dir(context: Context): File =
        File(File(context.applicationContext.filesDir, "models"), "tts/breeze")

    private fun fileOf(context: Context, kind: Kind): File = File(dir(context), kind.fileName)

    private fun voiceFileOf(context: Context, id: String): File = File(File(dir(context), VOICE_DIR), "$id.wav")

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ── 音色库 ──

    /** 保护音色列表的"读出来-改-写回"（导入在后台线程，删除、选定在界面线程） */
    private val voiceStoreLock = Any()

    /** 读音色库；参考录音文件已经不在的条目忽略。 */
    private fun readVoices(context: Context): List<BreezeVoice> {
        val raw = prefs(context).getString(PREF_VOICES, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                BreezeVoice(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    seconds = o.optDouble("seconds", 0.0).toFloat(),
                    refText = o.optString("refText", ""),
                    consentAt = o.optLong("consentAt", 0L)
                )
            }.filter { voiceFileOf(context, it.id).isFile }
        }.getOrElse {
            SecureLog.w(TAG, "音色列表读取失败：${it.message}")
            emptyList()
        }
    }

    private fun writeVoices(context: Context, voices: List<BreezeVoice>) {
        val array = JSONArray()
        voices.forEach { v ->
            array.put(
                JSONObject()
                    .put("id", v.id)
                    .put("name", v.name)
                    .put("seconds", v.seconds.toDouble())
                    .put("refText", v.refText)
                    .put("consentAt", v.consentAt)
            )
        }
        prefs(context).edit().putString(PREF_VOICES, array.toString()).apply()
    }

    private fun selectedVoiceIn(context: Context, voices: List<BreezeVoice>): String? {
        val id = prefs(context).getString(PREF_SELECTED_VOICE, null)
        return id?.takeIf { wanted -> voices.any { it.id == wanted } }
    }

    /** 有没有可用的自添加音色（角色另选的，或语音页选定的）。 */
    fun hasUsableVoice(context: Context, requested: String?): Boolean =
        effectiveVoiceId(context.applicationContext, requested) != null

    /**
     * 这次合成应该用哪个音色：角色另选的（还在库里的话）优先，其次语音页选定的；
     * 都没有返回 null（不合成）。
     */
    private fun effectiveVoiceId(context: Context, requested: String?): String? {
        val voices = readVoices(context)
        return requested?.takeIf { wanted -> voices.any { it.id == wanted } } ?: selectedVoiceIn(context, voices)
    }

    /** 旧版本的单个自定义音色搬进音色库并选定它（声音和升级前一样）。 */
    private fun migrateLegacyVoice(context: Context): Unit = synchronized(voiceStoreLock) {
        val legacy = File(dir(context), LEGACY_VOICE_FILE)
        val p = prefs(context)
        if (!legacy.isFile || legacy.length() <= 0L) return@synchronized
        val id = "v${System.currentTimeMillis()}"
        val target = voiceFileOf(context, id)
        target.parentFile?.mkdirs()
        if (!legacy.renameTo(target)) return@synchronized
        val name = p.getString(LEGACY_PREF_VOICE_NAME, null)?.substringBeforeLast('.') ?: "自定义音色"
        val voice = BreezeVoice(
            id = id,
            name = name,
            seconds = p.getFloat(LEGACY_PREF_VOICE_SECONDS, 0f),
            refText = p.getString(LEGACY_PREF_VOICE_TEXT, "").orEmpty(),
            consentAt = p.getLong(LEGACY_PREF_VOICE_CONSENT_AT, 0L)
        )
        writeVoices(context, readVoices(context) + voice)
        p.edit()
            .putString(PREF_SELECTED_VOICE, id)
            .remove(LEGACY_PREF_VOICE_NAME).remove(LEGACY_PREF_VOICE_TEXT)
            .remove(LEGACY_PREF_VOICE_SECONDS).remove(LEGACY_PREF_VOICE_CONSENT_AT)
            .apply()
        SecureLog.i(TAG, "旧的自定义音色已搬进音色库")
    }

    // ── 状态刷新 ──

    /** 进入设置页时调用：按磁盘上的文件重新算"已导入"状态 */
    fun refresh(context: Context) {
        val app = context.applicationContext
        // 清理残留：旧版本把 codec 存成 breeze-codec.gguf（改成官方文件名；新文件已存在就直接删掉旧的，省几百 MB），
        // 以及复制到一半被中断留下的 .part 临时文件（可能有好几 GB）
        run {
            val legacy = File(dir(app), "breeze-codec.gguf")
            val canonical = fileOf(app, Kind.CODEC)
            if (legacy.isFile) {
                if (!canonical.exists()) legacy.renameTo(canonical) else legacy.delete()
            }
            if (_state.value.copyingLabel == null) {
                dir(app).listFiles { f -> f.name.endsWith(".part") }?.forEach { it.delete() }
            }
        }
        migrateLegacyVoice(app)
        val p = prefs(app)
        fun nameOf(kind: Kind): String? {
            val f = fileOf(app, kind)
            return if (f.isFile && f.length() > 0L) (p.getString(kind.prefKey, null) ?: kind.fileName) else null
        }
        val voices = readVoices(app)
        _state.update {
            it.copy(
                modelName = nameOf(Kind.MODEL),
                codecName = nameOf(Kind.CODEC),
                loaded = session != null,
                voices = voices,
                selectedVoiceId = selectedVoiceIn(app, voices)
            )
        }
    }

    // ── 导入（复制进 App） ──

    fun startImport(context: Context, uri: Uri, kind: Kind) {
        val app = context.applicationContext
        if (_state.value.copyingLabel != null || _state.value.loading) return
        _state.update { it.copy(error = null, copyingLabel = kind.label, copiedBytes = 0L, totalBytes = 0L) }
        scope.launch {
            val target = fileOf(app, kind)
            val tmp = File(target.parentFile, kind.fileName + ".part")
            try {
                var pickedName: String? = null
                var size = 0L
                app.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0) pickedName = c.getString(ni)
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    }
                }

                // 换文件前先释放内存里的旧模型
                mutex.withLock { unloadLocked() }

                target.parentFile?.mkdirs()
                if (size > 0L && app.filesDir.usableSpace < size + 64L * 1024 * 1024) {
                    throw IllegalStateException("手机剩余空间不足：需要约 ${size / 1024 / 1024} MB")
                }
                _state.update { it.copy(totalBytes = size, loaded = false) }

                if (tmp.exists()) tmp.delete()
                val input = app.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("无法读取所选文件")
                input.use { ins ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(COPY_BUFFER)
                        var total = 0L
                        var lastReported = 0L
                        var first = true
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            if (first) {
                                first = false
                                // GGUF 文件开头固定是 "GGUF" 四个字节
                                val ok = n >= 4 && buf[0] == 'G'.code.toByte() && buf[1] == 'G'.code.toByte() &&
                                    buf[2] == 'U'.code.toByte() && buf[3] == 'F'.code.toByte()
                                if (!ok) throw IllegalStateException("这不是 GGUF 文件，请重新选择")
                            }
                            out.write(buf, 0, n)
                            total += n
                            if (total - lastReported >= PROGRESS_STEP) {
                                lastReported = total
                                _state.update { it.copy(copiedBytes = total) }
                            }
                        }
                        if (total < 1024L) throw IllegalStateException("文件太小，不是有效的模型文件")
                        _state.update { it.copy(copiedBytes = total) }
                    }
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) throw IllegalStateException("保存文件失败")
                prefs(app).edit().putString(kind.prefKey, pickedName ?: kind.fileName).apply()
                SecureLog.i(TAG, "已导入 ${kind.label}: ${target.length()} bytes")
                _state.update { it.copy(copyingLabel = null, copiedBytes = 0L, totalBytes = 0L) }
                refresh(app)
            } catch (e: CancellationException) {
                tmp.delete()
                throw e
            } catch (t: Throwable) {
                tmp.delete()
                SecureLog.e(TAG, "导入失败", t)
                _state.update {
                    it.copy(copyingLabel = null, copiedBytes = 0L, totalBytes = 0L, error = "导入失败：${t.message ?: t.javaClass.simpleName}")
                }
                refresh(app)
            }
        }
    }

    // ── 加载 / 卸载 ──

    fun load(context: Context) {
        val app = context.applicationContext
        scope.launch { loadInternal(app) }
    }

    /**
     * 确保模型已在内存里：没加载但文件齐全就现场加载（重启 App 后第一次语音回复会走这里）。
     * 返回是否可以合成；失败原因在 [state] 的 error 里。
     */
    suspend fun ensureLoaded(context: Context): Boolean {
        if (session != null) return true
        val app = context.applicationContext
        refresh(app)
        if (!_state.value.filesReady) return false
        loadInternal(app)
        return session != null
    }

    private suspend fun loadInternal(app: Context) {
        mutex.withLock {
            if (session != null) {
                _state.update { it.copy(loaded = true, loading = false, error = null) }
                return
            }
            openSessionLocked(app, effectiveVoiceId(app, null))
        }
    }

    /**
     * 打开模型会话并设置音色（[voiceId] = null 先不设）。调用方必须已持有 [mutex] 且当前没有会话。
     * 失败不抛异常，原因写在 [state] 的 error 里。
     */
    private fun openSessionLocked(app: Context, voiceId: String?) {
        val modelFile = fileOf(app, Kind.MODEL)
        val codecFile = fileOf(app, Kind.CODEC)
        if (!modelFile.isFile || !codecFile.isFile) {
            _state.update { it.copy(loaded = false, loading = false, error = "请先导入模型文件和 codec 文件") }
            return
        }
        _state.update { it.copy(loading = true, loaded = false, error = null) }
        var opened: Pointer? = null   // 已打开但还没交给 session 的会话；中途任何一步失败都要关掉，避免泄漏几 GB 内存
        try {
            // 参考录音编码结果缓存：CrispASR 文档说同一段参考录音再次合成时可以跳过编码，用这个环境变量指定缓存目录（Breeze 后端是否接入了这个缓存，需要实测）
            runCatching {
                val dir = File(app.cacheDir, "crispasr-ref").apply { mkdirs() }
                android.system.Os.setenv("CRISPASR_TTS_REF_CACHE_DIR", dir.absolutePath, true)
            }
            installNativeLogCapture(app)
            val loadLogStart = nativeLogFile?.length() ?: 0L
            val lib = nativeApi()
            val threads = PerfPrefs.ttsThreads(app)
            val s = lib.crispasr_session_open(modelFile.absolutePath, threads)
                ?: throw IllegalStateException("模型打不开：可能是 so 里没有 breeze 后端，或内存不足")
            opened = s
            val rc = lib.crispasr_session_set_codec_path(s, codecFile.absolutePath)
            if (rc != 0) SecureLog.w(TAG, "set_codec_path 返回 $rc")

            // 自定义音色（必须在 codec 设置之后，编码参考音频要用 codec）
            var voiceRc: Int? = null
            val voice = voiceId?.let { id -> readVoices(app).firstOrNull { it.id == id } }
            if (voice != null) {
                val vrc = lib.crispasr_session_set_voice(s, voiceFileOf(app, voice.id).absolutePath, voice.refText.ifEmpty { null })
                voiceRc = vrc
                if (vrc != 0) {
                    throw IllegalStateException(
                        "音色「${voice.name}」设置失败（返回码 $vrc）。可能是这个后端暂不支持声音克隆，" +
                            "或参考录音/文字稿有问题。可以删掉这个音色或改选别的"
                    )
                }
            }
            appliedVoiceId = voice?.id
            // 记下加载阶段的返回码和原生日志，合成失败时一起显示，方便排查
            loadNotes = buildString {
                append("codec=").append(codecFile.name).append(" (").append(codecFile.length() / 1024 / 1024).append("MB)")
                append(" 设置返回码=").append(rc)
                voiceRc?.let { append(" 音色返回码=").append(it) }
                val l = nativeLogTail(loadLogStart)
                if (l.isNotBlank()) {
                    append("\n").append(l)
                    AppLog.diag("CrispASR", "加载 · 原生日志：$l")
                }
            }
            val backend = runCatching { lib.crispasr_session_backend(s) }.getOrNull()
            backendName = backend
            sampleRate = runCatching { lib.crispasr_session_output_sample_rate(s) }.getOrDefault(0)
                .takeIf { it > 0 } ?: 24000
            session = s
            opened = null   // 所有权交给 session，之后由 unloadLocked 负责关闭
            SecureLog.i(TAG, "Breeze 已加载 backend=$backend sampleRate=$sampleRate threads=$threads")
            _state.update { it.copy(loading = false, loaded = true, error = null, backend = backend) }
        } catch (t: Throwable) {
            opened?.let { p -> runCatching { api?.crispasr_session_close(p) } }
            if (t is CancellationException) throw t
            SecureLog.e(TAG, "加载失败", t)
            val msg = if (t is UnsatisfiedLinkError) "原生库加载失败：${t.message}" else (t.message ?: t.javaClass.simpleName)
            appliedVoiceId = null
            _state.update { it.copy(loading = false, loaded = false, error = msg) }
        }
    }

    /**
     * 合成前把会话的音色换成 [wanted]（null = 不带音色的新会话，只在加载时用）。调用方必须已持有 [mutex]。
     * 先试直接换；换回自带声音（没有"取消音色"的接口）或直接换失败时，关掉会话重新打开。
     */
    private fun switchVoiceLocked(app: Context, wanted: String?) {
        if (wanted == appliedVoiceId) return
        val s = session ?: return
        val lib = api ?: return
        val voice = wanted?.let { id -> readVoices(app).firstOrNull { it.id == id } }
        if (voice != null) {
            val startedAt = System.currentTimeMillis()
            val rc = lib.crispasr_session_set_voice(s, voiceFileOf(app, voice.id).absolutePath, voice.refText.ifEmpty { null })
            AppLog.diag("CrispASR", "切换音色 返回码=$rc 耗时=${System.currentTimeMillis() - startedAt}ms")
            if (rc == 0) {
                appliedVoiceId = voice.id
                return
            }
        }
        unloadLocked()
        openSessionLocked(app, voice?.id)
        if (session == null) {
            throw IllegalStateException(_state.value.error ?: "切换音色时重新加载模型失败")
        }
    }

    fun unload() {
        scope.launch {
            mutex.withLock { unloadLocked() }
            _state.update { it.copy(loaded = false, loading = false, backend = null) }
        }
    }

    private fun unloadLocked() {
        appliedVoiceId = null
        val s = session ?: return
        session = null
        runCatching { api?.crispasr_session_close(s) }
        SecureLog.i(TAG, "Breeze 已从内存卸载")
    }

    // ── 删除文件 ──

    /** 删除已导入的模型和 codec（音色库单独管理，不受影响） */
    fun deleteFiles(context: Context) {
        val app = context.applicationContext
        scope.launch {
            mutex.withLock {
                unloadLocked()
                Kind.values().forEach { fileOf(app, it).delete() }
                prefs(app).edit().remove(Kind.MODEL.prefKey).remove(Kind.CODEC.prefKey).apply()
            }
            _state.update { it.copy(error = null, loaded = false, loading = false) }
            refresh(app)
        }
    }

    // ── 自定义音色 ──

    /**
     * 往音色库里添加一个自定义音色：参考录音（WAV，2–30 秒）+ 它的逐字文字稿。
     * [consent] 必须为 true：调用方要先让用户确认"声音是本人的，或所有者已同意"。
     * 添加后**不会**自动选定，点了才换。名字取录音文件名。
     */
    fun importVoice(context: Context, uri: Uri, refText: String, consent: Boolean) {
        val app = context.applicationContext
        val text = refText.trim()
        if (!consent) {
            _state.update { it.copy(error = "请先勾选确认：声音是本人的，或所有者已同意") }
            return
        }
        if (text.isEmpty()) {
            _state.update { it.copy(error = "请先填写参考录音的逐字文字稿") }
            return
        }
        if (_state.value.copyingLabel != null || _state.value.loading) return
        _state.update { it.copy(error = null, copyingLabel = "参考音频", copiedBytes = 0L, totalBytes = 0L) }
        scope.launch {
            val id = "v${System.currentTimeMillis()}"
            val target = voiceFileOf(app, id)
            val tmp = File(target.parentFile, "$id.part")
            try {
                var pickedName: String? = null
                var size = 0L
                app.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0) pickedName = c.getString(ni)
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    }
                }
                if (size > MAX_VOICE_BYTES) {
                    throw IllegalStateException("文件太大（${size / 1024 / 1024} MB），参考录音请剪到 30 秒以内")
                }
                target.parentFile?.mkdirs()
                if (tmp.exists()) tmp.delete()
                val input = app.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("无法读取所选文件")
                input.use { ins ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            total += n
                            if (total > MAX_VOICE_BYTES) {
                                throw IllegalStateException("文件太大，参考录音请剪到 30 秒以内")
                            }
                        }
                    }
                }
                val seconds = readWavSeconds(tmp)
                if (seconds < MIN_VOICE_SECONDS) {
                    throw IllegalStateException("录音太短（%.1f 秒），请用 2 秒以上、最好 5–15 秒的录音".format(seconds))
                }
                if (seconds > MAX_VOICE_SECONDS) {
                    throw IllegalStateException("录音太长（%.0f 秒），请剪到 30 秒以内".format(seconds))
                }

                if (!tmp.renameTo(target)) throw IllegalStateException("保存参考录音失败")
                synchronized(voiceStoreLock) {
                    val voice = BreezeVoice(
                        id = id,
                        name = pickedName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "自定义音色",
                        seconds = seconds,
                        refText = text,
                        consentAt = System.currentTimeMillis()
                    )
                    writeVoices(app, readVoices(app) + voice)
                }
                // 留一条同意确认的本地记录（用户在界面上勾选了确认）
                SecureLog.i(TAG, "[CONSENT] 自定义音色已添加，用户已确认声音为本人或已获所有者同意 seconds=$seconds")
                _state.update { it.copy(copyingLabel = null, copiedBytes = 0L, totalBytes = 0L) }
                refresh(app)
            } catch (e: CancellationException) {
                tmp.delete()
                throw e
            } catch (t: Throwable) {
                tmp.delete()
                SecureLog.e(TAG, "保存自定义音色失败", t)
                _state.update {
                    it.copy(copyingLabel = null, copiedBytes = 0L, totalBytes = 0L, error = "保存音色失败：${t.message ?: t.javaClass.simpleName}")
                }
                refresh(app)
            }
        }
    }

    /** 选定语音页的默认音色（所有没有另选的角色都用它）；下一次合成时生效。 */
    fun selectVoice(context: Context, voiceId: String) {
        val app = context.applicationContext
        prefs(app).edit().putString(PREF_SELECTED_VOICE, voiceId).apply()
        refresh(app)
    }

    /**
     * 从音色库删除一个音色。删掉的是选定的那个时**不自动选别的**，回到"未选定"（这时不合成），
     * 由用户自己再点；另选了它的角色回到跟随默认。
     */
    fun deleteVoice(context: Context, voiceId: String) {
        val app = context.applicationContext
        synchronized(voiceStoreLock) {
            writeVoices(app, readVoices(app).filterNot { it.id == voiceId })
            voiceFileOf(app, voiceId).delete()
            if (prefs(app).getString(PREF_SELECTED_VOICE, null) == voiceId) {
                prefs(app).edit().remove(PREF_SELECTED_VOICE).apply()
            }
        }
        refresh(app)
    }

    /** 读 WAV 头算时长（秒）；不是可用的 WAV 就抛带中文提示的异常。 */
    private fun readWavSeconds(f: File): Float {
        java.io.RandomAccessFile(f, "r").use { raf ->
            val len = raf.length()
            val notWav = IllegalStateException("不是有效的 WAV 文件，请选择 .wav 格式的录音（其他格式请先转成 WAV）")
            if (len < 44L) throw notWav
            val head = ByteArray(12)
            raf.readFully(head)
            if (String(head, 0, 4, Charsets.US_ASCII) != "RIFF" || String(head, 8, 4, Charsets.US_ASCII) != "WAVE") throw notWav

            var channels = 0
            var rate = 0
            var bits = 0
            var dataBytes = -1L
            var pos = 12L
            val ch = ByteArray(8)
            while (pos + 8 <= len) {
                raf.seek(pos)
                raf.readFully(ch)
                val id = String(ch, 0, 4, Charsets.US_ASCII)
                val size = le32(ch, 4)
                if (id == "fmt ") {
                    val fmt = ByteArray(16)
                    raf.readFully(fmt)
                    val tag = le16(fmt, 0)
                    if (tag != 1 && tag != 3 && tag != 0xFFFE) {
                        throw IllegalStateException("WAV 编码不支持，请用 16 位 PCM 的 WAV")
                    }
                    channels = le16(fmt, 2)
                    rate = le32(fmt, 4).toInt()
                    bits = le16(fmt, 14)
                } else if (id == "data") {
                    dataBytes = if (size == 0L || size == 0xFFFFFFFFL || pos + 8 + size > len) len - (pos + 8) else size
                    break
                }
                pos += 8 + size + (size and 1L)
            }
            if (channels <= 0 || rate <= 0 || bits < 8 || dataBytes < 0L) throw notWav
            return dataBytes.toFloat() / (rate.toFloat() * channels * (bits / 8f))
        }
    }

    private fun le16(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, o: Int): Long =
        le16(b, o).toLong() or (le16(b, o + 2).toLong() shl 16)

    // ── 合成 ──

    /**
     * 依次合成几段文字，整个过程只拿一次引擎锁（中途不会被卸载/删除插进来）。
     * [voiceId] 是角色另选的音色，null = 跟随语音页选定的。音色和当前不一样时先切换。
     * 返回（每段各自的单声道 PCM -1..1，采样率）。必须先 [load]。
     */
    suspend fun synthesize(context: Context, text: String, voiceId: String?): Pair<FloatArray, Int> = mutex.withLock {
        if (session == null) throw IllegalStateException("Breeze 模型未加载，请先在语音设置里打开开关")
        _state.update { it.copy(synthesizing = true) }
        try {
            val app = context.applicationContext
            val voice = effectiveVoiceId(app, voiceId)
                ?: throw IllegalStateException("没有选定自添加的音色（不用模型原声），请到语音页添加并选定")
            switchVoiceLocked(app, voice)
            val s = session ?: throw IllegalStateException("Breeze 模型未加载，请先在语音设置里打开开关")
            val lib = api ?: throw IllegalStateException("原生库未初始化")
            synthesizeOneLocked(s, lib, text) to sampleRate
        } finally {
            _state.update { it.copy(synthesizing = false) }
        }
    }

    /** 合成一段文字。调用方必须已持有 [mutex]。 */
    private fun synthesizeOneLocked(s: Pointer, lib: CrispAsrNative, text: String): FloatArray {
        val count = IntByReference(0)
        trimNativeLog()
        val logStart = nativeLogFile?.length() ?: 0L
        val ptr = lib.crispasr_session_synthesize(s, text, count)
        if (ptr == null || count.value <= 0) {
            if (ptr != null) runCatching { lib.crispasr_pcm_free(ptr) }
            val detail = try {
                lib.crispasr_session_last_synth_error(s)
            } catch (t: Throwable) {
                "（读取错误详情失败：${t.message}）"
            }
            val nativeLog = nativeLogTail(logStart)
            SecureLog.w(TAG, "synthesize 失败 backend=$backendName samples=${count.value} detail=$detail log=$nativeLog")
            val sb = StringBuilder("合成失败（后端=${backendName ?: "未知"}，样本数=${count.value}，字数=${text.length}）")
            if (!detail.isNullOrBlank()) sb.append("\n错误：").append(detail)
            if (nativeLog.isNotBlank()) sb.append("\n原生日志：").append(nativeLog)
            if (loadNotes.isNotBlank()) sb.append("\n加载信息：").append(loadNotes)
            throw IllegalStateException(sb.toString())
        }
        nativeLogTail(logStart).takeIf { it.isNotBlank() }?.let { AppLog.d("CrispASR", "合成 · 原生日志：$it") }
        try {
            return ptr.getFloatArray(0, count.value)
        } finally {
            lib.crispasr_pcm_free(ptr)
        }
    }

    // ── 原生日志（排查用）──

    /** 把 native 层写到 stderr 的内容重定向到 cacheDir 下的文件，合成失败时把最后一段附在报错里 */
    private fun installNativeLogCapture(app: Context) {
        if (nativeLogFile != null) return
        runCatching {
            val f = File(app.cacheDir, "crispasr-native.log")
            if (f.exists() && f.length() > 1_000_000L) f.delete()
            val fos = java.io.FileOutputStream(f, true)
            android.system.Os.dup2(fos.fd, android.system.OsConstants.STDERR_FILENO)
            fos.close()
            nativeLogFile = f
        }.onFailure { SecureLog.w(TAG, "无法捕获原生日志：${it.message}") }
    }

    /** 原生日志每次合成都会追加几行，超过 1MB 就清空，避免缓存目录里越积越大 */
    private fun trimNativeLog() {
        val f = nativeLogFile ?: return
        if (f.length() > 1_000_000L) {
            runCatching { java.io.RandomAccessFile(f, "rw").use { it.setLength(0L) } }
        }
    }

    private fun nativeLogTail(fromOffset: Long): String {
        val f = nativeLogFile ?: return ""
        return runCatching {
            val len = f.length()
            val start = maxOf(fromOffset, len - 1500L).coerceAtLeast(0L)
            if (len <= start) return@runCatching ""
            java.io.RandomAccessFile(f, "r").use { raf ->
                raf.seek(start)
                val b = ByteArray((len - start).toInt())
                raf.readFully(b)
                String(b, Charsets.UTF_8).trim()
            }
        }.getOrDefault("")
    }

    // ── 原生库 ──

    private fun nativeApi(): CrispAsrNative {
        api?.let { return it }
        val loaded = Native.load(
            "crispasr",
            CrispAsrNative::class.java,
            mapOf(Library.OPTION_STRING_ENCODING to "UTF-8")   // 中文文本必须按 UTF-8 传给 C 层
        )
        api = loaded
        return loaded
    }
}
