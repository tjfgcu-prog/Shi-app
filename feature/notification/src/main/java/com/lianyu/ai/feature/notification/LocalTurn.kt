package com.lianyu.ai.feature.notification

import android.content.Context
import com.lianyu.ai.common.AppSettingsStore
import com.lianyu.ai.common.LocalModelQueue
import com.lianyu.ai.domain.LocalModelProvider
import com.lianyu.ai.domain.ServiceRegistry

/** 本地模式：主动消息和聊天回复排同一条本地模型队列；云端模式直接执行。 */
internal suspend fun <T> inLocalQueue(context: Context, setQueued: (Boolean) -> Unit, block: suspend () -> T): T {
    if (!AppSettingsStore(context).getAiModeLocal()) return block()
    return LocalModelQueue.withTurn(
        LocalModelQueue.Priority.TEXT,
        onQueued = { setQueued(true) },
        onStart = { setQueued(false) }
    ) {
        ServiceRegistry.get(LocalModelProvider::class.java)?.awaitIdle()
        block()
    }
}
