package com.lianyu.ai.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 哪些角色正在后台生成主动消息（进程级）。聊天页据此和自己发起的回复一样处理：
 * 发送键置灰、长按菜单打不开，顶部显示"正在输入"或"排队中"。
 */
object BackgroundGeneration {
    private val _queued = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    /** 角色编号 → 是否还在排队（false = 正在生成）。 */
    val state: StateFlow<Map<Long, Boolean>> = _queued.asStateFlow()

    /** 生成 [companionId] 的主动消息；[block] 里用传入的函数报告是否在排队。 */
    suspend fun <T> track(companionId: Long, block: suspend (setQueued: (Boolean) -> Unit) -> T): T {
        fun set(queued: Boolean) = _queued.update { it + (companionId to queued) }
        set(false)
        try {
            return block(::set)
        } finally {
            _queued.update { it - companionId }
        }
    }
}
