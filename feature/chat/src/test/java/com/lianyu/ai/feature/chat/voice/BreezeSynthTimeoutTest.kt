package com.lianyu.ai.feature.chat.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BreezeSynthTimeoutTest {

    @Test
    fun timeoutGrowsWithTheNumberOfCharacters() {
        assertEquals(60_000L + 9_000L * 35, breezeSynthTimeoutMs(35))
        assertEquals(60_000L + 9_000L * 76, breezeSynthTimeoutMs(76))
        assertTrue(breezeSynthTimeoutMs(76) > breezeSynthTimeoutMs(35))
    }

    @Test
    fun emptyTextStillGetsTheBaseTimeout() {
        assertEquals(60_000L, breezeSynthTimeoutMs(0))
        assertEquals(60_000L, breezeSynthTimeoutMs(-3))
    }

    @Test
    fun timeoutIsCappedAtFifteenMinutes() {
        assertEquals(900_000L, breezeSynthTimeoutMs(10_000))
    }
}
