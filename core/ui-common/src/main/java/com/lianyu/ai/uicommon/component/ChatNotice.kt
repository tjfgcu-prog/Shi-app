package com.lianyu.ai.uicommon.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * 聊天页 / 群聊页的提示：显示成顶栏正下方的一行小字（居中、半透明，和时间分隔行同款），
 * 过几秒自动消失；不存进聊天记录，也不随聊天列表滑动。
 *
 * 用法：页面里 `val notice = rememberChatNoticeState()`，要提示时 `notice.show("…")`，
 * 在顶栏下面放一个 `ChatNoticeText(notice)`。
 */
@Stable
class ChatNoticeState {

    class Notice(val text: String, val durationMs: Long)

    /** 当前显示的提示；没有就是 null。 */
    var current by mutableStateOf<Notice?>(null)
        private set

    /** 显示一条提示；新的会顶掉旧的（同样的文字再来一次也会重新计时）。 */
    fun show(message: String, durationMs: Long = SHORT_MS) {
        current = Notice(message, durationMs)
    }

    internal fun dismiss(notice: Notice) {
        if (current === notice) current = null
    }

    companion object {
        /** 一般提示的停留时间 */
        const val SHORT_MS = 4_000L

        /** 错误、被拦下等需要看清的提示的停留时间 */
        const val LONG_MS = 10_000L
    }
}

/** 创建提示状态，并负责到时间自动让提示消失。 */
@Composable
fun rememberChatNoticeState(): ChatNoticeState {
    val state = remember { ChatNoticeState() }
    val current = state.current
    LaunchedEffect(current) {
        if (current != null) {
            delay(current.durationMs)
            state.dismiss(current)
        }
    }
    return state
}

/** 提示文字：小字、居中、半透明。没有提示时什么都不画。 */
@Composable
fun ChatNoticeText(state: ChatNoticeState, modifier: Modifier = Modifier) {
    val current = state.current ?: return
    Text(
        text = current.text,
        fontSize = 12.sp,
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, top = 6.dp)
    )
}
