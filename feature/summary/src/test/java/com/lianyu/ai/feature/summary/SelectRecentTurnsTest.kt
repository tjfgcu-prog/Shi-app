package com.lianyu.ai.feature.summary

import org.junit.Assert.assertEquals
import org.junit.Test

class SelectRecentTurnsTest {

    private fun turn(n: Int, len: Int) = "t$n" + "x".repeat(len - 2)

    @Test
    fun keepsEverythingWhenItFits() {
        val turns = listOf(turn(1, 100), turn(2, 100), turn(3, 100))
        assertEquals(turns, selectRecentTurns(turns, 1000))
    }

    @Test
    fun dropsOldestTurnsFirstWhenOverBudget() {
        val turns = listOf(turn(1, 300), turn(2, 300), turn(3, 300), turn(4, 300))
        // 预算 700：只能放下最近两轮（600），第三轮会超
        assertEquals(listOf(turn(3, 300), turn(4, 300)), selectRecentTurns(turns, 700))
    }

    @Test
    fun alwaysKeepsTheNewestTurnEvenIfItAloneExceedsTheBudget() {
        val turns = listOf(turn(1, 100), turn(2, 900))
        assertEquals(listOf(turn(2, 900)), selectRecentTurns(turns, 500))
    }

    @Test
    fun emptyInputGivesEmpty() {
        assertEquals(emptyList<String>(), selectRecentTurns(emptyList(), 500))
    }

    @Test
    fun keepsChronologicalOrder() {
        val turns = (1..6).map { turn(it, 100) }
        assertEquals((4..6).map { turn(it, 100) }, selectRecentTurns(turns, 350))
    }
}
