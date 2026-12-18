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

/**
 * 把这一回合要回复的用户消息排到最后，让小模型一眼看出该回答哪句。
 *
 * 用户连发两条时，第一条的回复往往比第二条用户消息更晚入库，按时间排就成了
 * "问1、问2、答1"：末尾是对方自己的话，模型以为已经答完，于是答非所问。这里：
 * - 这一回合的用户消息（[turnIds]）单独拿出来，按原顺序放到最后；
 * - 比这一回合更晚才发的用户消息（编号更大）留给下一回合，这次不放；
 * - 其余消息（包括迟到的、对前一条的回复）保持原顺序放在前面。
 * [turnIds] 为空（如重新生成），或在 [messages] 里一条都找不到时原样返回（免得把最新的用户消息丢了）。
 */
internal fun arrangeForTurn(messages: List<ChatMessage>, turnIds: Set<Long>): List<ChatMessage> {
    val lastTurnId = turnIds.maxOrNull() ?: return messages
    val turn = messages.filter { it.id in turnIds }
    if (turn.isEmpty()) return messages
    val before = messages.filter { it.id !in turnIds && !(it.isFromUser && it.id > lastTurnId) }
    return before + turn
}
