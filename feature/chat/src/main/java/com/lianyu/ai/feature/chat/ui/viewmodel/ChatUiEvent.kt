package com.lianyu.ai.feature.chat.ui.viewmodel

import androidx.compose.runtime.Stable

/**
 * One-shot UI events emitted by ChatViewModel via SharedFlow.
 * These are consumed exactly once by the UI layer — unlike StateFlow
 * which retains the last value and re-emits on resubscription.
 */
@Stable
sealed class ChatUiEvent {
    /** 可恢复的错误或被拦下的提示：在顶栏下方显示一行小字（不存进聊天记录） */
    data class Error(val message: String) : ChatUiEvent()
}
