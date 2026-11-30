package com.lianyu.ai.feature.chat.voice

import android.content.Context
import android.content.SharedPreferences
import com.lianyu.ai.common.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 一条消息的语音状态。没有记录 = 不在排队、不在合成、也没失败，按消息本身的样子显示。 */
enum class VoiceSynthStatus {
    /** 排队中，前面还有语音在合成：语音条位置显示"准备说……" */
    WAITING,

    /** 正在合成：语音条位置显示"正在说话……"（不可点击、不可手动停止） */
    SYNTHESIZING,

    /** 合成失败/超时/被中断：语音条位置显示"对方还在思考"，长按可重新合成 */
    FAILED
}

/**
 * 进程级的语音状态表（消息 id → 状态），同时存在本地，重启 App 后还在。
 *
 * 合成发生在进程级的 [VoiceSynthQueue] 里（离开聊天页也会继续），所以状态也放在 ViewModel 之外；
 * 聊天气泡订阅 [states]，决定语音条位置显示什么。
 *
 * 排队中和合成中的状态只在当前进程里有意义：App 被杀、手机关机等意外中断后，
 * 下次启动时 [attach] 会把它们统一改成 [VoiceSynthStatus.FAILED]。
 */
object VoiceSynthState {
    private const val PREFS_NAME = "voice_synth_state"

    private val _states = MutableStateFlow<Map<Long, VoiceSynthStatus>>(emptyMap())
    val states: StateFlow<Map<Long, VoiceSynthStatus>> = _states.asStateFlow()

    /** 消息 id → 所属角色 id，清空某个角色的聊天记录时用 */
    private val companionOf = HashMap<Long, Long>()

    @Volatile
    private var prefs: SharedPreferences? = null

    /** App 启动时调用一次：读回上次的状态，并把没做完的统一改成失败。 */
    @Synchronized
    fun attach(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val loaded = HashMap<Long, VoiceSynthStatus>()
        val editor = p.edit()
        var interrupted = 0
        for ((key, value) in p.all) {
            val id = key.toLongOrNull()
            val parts = (value as? String)?.split(':')
            val status = parts?.firstOrNull()?.let { name -> VoiceSynthStatus.values().firstOrNull { it.name == name } }
            val companionId = parts?.getOrNull(1)?.toLongOrNull()
            if (id == null || status == null || companionId == null) {
                editor.remove(key)
                continue
            }
            // 上个进程没做完的（排队中、合成中）：进程已经没了，一律算失败
            loaded[id] = VoiceSynthStatus.FAILED
            companionOf[id] = companionId
            if (status != VoiceSynthStatus.FAILED) {
                interrupted++
                editor.putString(key, encode(VoiceSynthStatus.FAILED, companionId))
            }
        }
        editor.apply()
        prefs = p
        _states.value = loaded
        if (interrupted > 0) {
            AppLog.diag("VoiceQueue", "语音队列 · 启动时有 $interrupted 条语音没做完（上次 App 被中断），已改成「对方还在思考」")
        }
    }

    fun statusOf(messageId: Long): VoiceSynthStatus? = _states.value[messageId]

    @Synchronized
    fun set(messageId: Long, companionId: Long, status: VoiceSynthStatus) {
        companionOf[messageId] = companionId
        _states.update { it + (messageId to status) }
        prefs?.edit()?.putString(messageId.toString(), encode(status, companionId))?.apply()
    }

    @Synchronized
    fun clear(messageId: Long) {
        companionOf.remove(messageId)
        _states.update { it - messageId }
        prefs?.edit()?.remove(messageId.toString())?.apply()
    }

    /** 清掉某个角色所有消息的语音状态（清空聊天记录时用），返回清掉了几条。 */
    @Synchronized
    fun clearCompanion(companionId: Long): Int {
        val ids = companionOf.filterValues { it == companionId }.keys
        if (ids.isEmpty()) return 0
        val editor = prefs?.edit()
        for (id in ids) {
            companionOf.remove(id)
            editor?.remove(id.toString())
        }
        editor?.apply()
        _states.update { it - ids }
        return ids.size
    }

    private fun encode(status: VoiceSynthStatus, companionId: Long) = "${status.name}:$companionId"
}
