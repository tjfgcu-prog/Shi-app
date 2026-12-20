package com.lianyu.ai.network.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsTextSplitterTest {

    @Test
    fun shortTextIsNotSplit() {
        assertEquals(listOf("你好呀"), TtsTextSplitter.split("你好呀", 35))
    }

    @Test
    fun cutsAtPunctuationInTheSecondHalfOfTheWindow() {
        // 窗口 10 字：「一二三四五六七八，九」里逗号在第 9 位 > 5，从逗号后切
        val text = "一二三四五六七八，九十甲乙丙丁"
        assertEquals(listOf("一二三四五六七八，", "九十甲乙丙丁"), TtsTextSplitter.split(text, 10))
    }

    @Test
    fun hardCutsWhenThereIsNoGoodPunctuation() {
        assertEquals(listOf("一二三四五", "六七八九十", "甲"), TtsTextSplitter.split("一二三四五六七八九十甲", 5))
    }

    @Test
    fun everyPieceStaysWithinTheLimitAndNothingIsLost() {
        val text = "哎呀，清月你这也太会撩啦，人家都要害羞死咯～\n哼，那你要答应我，今晚必须给我讲个超级好听的故事哦。不然不然我就一直赖在你怀里不起来了啦。"
        val pieces = TtsTextSplitter.split(text, TtsTextSplitter.BREEZE_MAX_CHARS)
        assertTrue(pieces.size > 1)
        assertTrue(pieces.all { it.length <= TtsTextSplitter.BREEZE_MAX_CHARS })
        assertEquals(text, pieces.joinToString(""))
    }
}
