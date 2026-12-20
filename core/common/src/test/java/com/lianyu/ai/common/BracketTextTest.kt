package com.lianyu.ai.common

import org.junit.Assert.assertEquals
import org.junit.Test

class BracketTextTest {

    @Test
    fun removesFullWidthBracketsAtTheEnd() {
        assertEquals(
            "我都等不及想听你温柔的声音了呢。",
            BracketText.strip("我都等不及想听你温柔的声音了呢。（偷偷凑近你，眼睛亮晶晶地看着你）")
        )
    }

    @Test
    fun removesHalfWidthBracketsInTheMiddleAndAtTheStart() {
        assertEquals("哎呀，你好呀", BracketText.strip("(脸红)哎呀，（偷笑）你好呀"))
    }

    @Test
    fun supportsNestedBrackets() {
        assertEquals("好的。", BracketText.strip("好的。（心想（有点慌）真的吗）"))
    }

    @Test
    fun unclosedBracketRemovesTheRestOfTheText() {
        assertEquals("你好呀。", BracketText.strip("你好呀。（偷偷凑近"))
    }

    @Test
    fun strayClosingBracketIsKept() {
        assertEquals("好的）", BracketText.strip("好的）"))
    }

    @Test
    fun keepsOtherKindsOfBrackets() {
        assertEquals("看这个[微笑]【提示】", BracketText.strip("看这个[微笑]【提示】"))
    }

    @Test
    fun textWithoutBracketsIsUnchanged() {
        assertEquals("你好呀～\n今天开心吗？", BracketText.strip("你好呀～\n今天开心吗？"))
    }

    @Test
    fun linesLeftEmptyAreDropped() {
        assertEquals("第一句。\n第二句。", BracketText.strip("第一句。\n（动作）\n第二句。"))
    }

    @Test
    fun allBracketsReturnsTheOriginalText() {
        assertEquals("（脸红）", BracketText.strip("（脸红）"))
    }
}
