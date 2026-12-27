package com.lianyu.ai.uicommon.component

import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.lianyu.ai.common.AppLog
import kotlinx.coroutines.delay

/**
 * 聊天页 / 群聊页"出问题了"的提示：显示在顶部状态行（和"对方正在输入"同一个位置），
 * 过几秒变回原来的标题。不弹提示条，不存进聊天记录；内容同时记进实时日志。
 *
 * 用法：页面里 `val notice = rememberChatNoticeState()`，顶部标题处优先显示 `notice.current?.text`。
 */
@Stable
class ChatNoticeState {

    class Notice(val text: String)

    /** 当前显示的提示；没有就是 null。 */
    var current by mutableStateOf<Notice?>(null)
        private set

    /** 只显示，不记日志（ViewModel 发来的提示在发出时已经记过）。新的会顶掉旧的并重新计时。 */
    fun show(message: String) {
        current = Notice(message)
    }

    /** 页面自己发现的问题：记进日志并显示。 */
    fun fail(message: String) {
        AppLog.diag("提示", message.take(80))
        show(message)
    }

    internal fun dismiss(notice: Notice) {
        if (current === notice) current = null
    }

    companion object {
        /** 提示在顶部停留多久 */
        const val DURATION_MS = 6_000L
    }
}

/** 创建提示状态，并负责到时间自动让提示消失。 */
@Composable
fun rememberChatNoticeState(): ChatNoticeState {
    val state = remember { ChatNoticeState() }
    val current = state.current
    LaunchedEffect(current) {
        if (current != null) {
            delay(ChatNoticeState.DURATION_MS)
            state.dismiss(current)
        }
    }
    return state
}

/** 顶部状态行的文字（正在输入、正在整理摘要、出错原因）。 */
@Composable
fun ChatStatusText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        fontSize = 13.sp,
        lineHeight = 17.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth()
    )
}
