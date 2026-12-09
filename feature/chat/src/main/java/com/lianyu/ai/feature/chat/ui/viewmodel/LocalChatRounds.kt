package com.lianyu.ai.feature.chat.ui.viewmodel

import com.lianyu.ai.database.model.ChatMessage

/**
 * 把按时间排好序的聊天记录分成「轮」：
 * 一轮 = 用户这次发的（可能连发多条）消息 + 对方紧接着的整段回复，不管拆成几个气泡。
 * 新的一轮从"对方已经回复过之后，用户又发了一条"开始。
 * 开头如果是对方主动发的消息（还没有用户消息），归入第一轮。
 */
internal fun splitIntoRounds(messages: List<ChatMessage>): List<List<ChatMessage>> {
    val rounds = ArrayList<List<ChatMessage>>()
    var current = ArrayList<ChatMessage>()
    var hasUser = false
    var sawReply = false
    for (m in messages) {
        // 当前这一轮已经有用户消息、也有对方回复，这时又来一条用户消息 → 新的一轮
        if (m.isFromUser && hasUser && sawReply) {
            rounds.add(current)
            current = ArrayList()
            hasUser = false
            sawReply = false
        }
        current.add(m)
        if (m.isFromUser) hasUser = true else sawReply = true
    }
    if (current.isNotEmpty()) rounds.add(current)
    return rounds
}
