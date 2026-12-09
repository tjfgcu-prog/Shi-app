package com.lianyu.ai.feature.chat.ui.viewmodel

import com.lianyu.ai.database.model.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalChatRoundsTest {

    private fun user(text: String, t: Long) = ChatMessage(companionId = 1, content = text, isFromUser = true, timestamp = t)
    private fun ai(text: String, t: Long) = ChatMessage(companionId = 1, content = text, isFromUser = false, timestamp = t)

    private fun List<List<ChatMessage>>.texts() = map { round -> round.map { it.content } }

    @Test
    fun emptyHistoryHasNoRounds() {
        assertTrue(splitIntoRounds(emptyList()).isEmpty())
    }

    @Test
    fun consecutiveUserMessagesAndBubblesStayInOneRound() {
        val rounds = splitIntoRounds(
            listOf(user("u1", 1), user("u2", 2), ai("a1", 3), ai("a2", 4), user("u3", 5), ai("a3", 6))
        )
        assertEquals(listOf(listOf("u1", "u2", "a1", "a2"), listOf("u3", "a3")), rounds.texts())
    }

    @Test
    fun trailingUserMessageWithoutReplyIsTheCurrentRound() {
        val rounds = splitIntoRounds(listOf(user("u1", 1), ai("a1", 2), user("u2", 3)))
        assertEquals(listOf(listOf("u1", "a1"), listOf("u2")), rounds.texts())
    }

    @Test
    fun followUpAfterReplyBelongsToTheSameRound() {
        // 回复后又来一条对方主动追问，仍属于这一轮；下一条用户消息才开新一轮
        val rounds = splitIntoRounds(listOf(user("u1", 1), ai("a1", 2), ai("follow", 3), user("u2", 4), ai("a2", 5)))
        assertEquals(listOf(listOf("u1", "a1", "follow"), listOf("u2", "a2")), rounds.texts())
    }

    @Test
    fun leadingProactiveMessageJoinsTheFirstUserRound() {
        val rounds = splitIntoRounds(listOf(ai("hi", 1), user("u1", 2), ai("a1", 3), user("u2", 4)))
        assertEquals(listOf(listOf("hi", "u1", "a1"), listOf("u2")), rounds.texts())
    }

    @Test
    fun onlyProactiveMessagesFormOneRound() {
        val rounds = splitIntoRounds(listOf(ai("hi", 1), ai("hello", 2)))
        assertEquals(listOf(listOf("hi", "hello")), rounds.texts())
    }
}
