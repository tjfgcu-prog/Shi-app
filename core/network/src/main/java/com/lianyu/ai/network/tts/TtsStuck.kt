package com.lianyu.ai.network.tts

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 语音引擎卡死（单条远超正常时间还没结果）。原生合成打不断、引擎一直被占着，只能重启 App；
 * 之后的语音直接按失败处理，聊天页顶部一直提示。进程级，重启后自然清掉。
 */
object TtsStuck {
    const val MESSAGE = "语音引擎卡死，请重启 App"

    private const val MIN_LIMIT_MS = 20 * 60_000L
    private const val PER_CHAR_LIMIT_MS = 20_000L

    private val _stuck = MutableStateFlow(false)
    val stuck: StateFlow<Boolean> = _stuck.asStateFlow()

    /** 单条最多等多久：每字 20 秒，最少 20 分钟。正常合成不限时，超过它只当作卡死。 */
    fun limitMs(chars: Int): Long = maxOf(MIN_LIMIT_MS, chars * PER_CHAR_LIMIT_MS)

    internal fun mark() {
        _stuck.value = true
    }
}
