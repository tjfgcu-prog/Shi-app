package com.lianyu.ai.network

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalModelReplyTest {

    @Test
    fun stripsOwnNamePrefix() {
        assertEquals("你好呀", LocalModelReply.clean("小鱼：你好呀", "小鱼"))
        assertEquals("嗨", LocalModelReply.clean("小鱼:嗨", "小鱼"))
    }

    @Test
    fun stripsWrappingQuotes() {
        assertEquals("你好", LocalModelReply.clean("“你好”", "小鱼"))
        assertEquals("你好", LocalModelReply.clean("\"你好\"", "小鱼"))
    }

    @Test
    fun stripsSingleDanglingQuote() {
        assertEquals("你好", LocalModelReply.clean("“你好", "小鱼"))
    }

    @Test
    fun quotesAndNamePrefixTogether() {
        assertEquals("你好", LocalModelReply.clean("“小鱼：你好”", "小鱼"))
    }

    @Test
    fun dropsLinesTheModelWroteForTheUser() {
        assertEquals("好的", LocalModelReply.clean("好的\n用户：你呢", "小鱼"))
    }

    @Test
    fun dropsBlankLinesAndKeepsOtherLines() {
        assertEquals("第一句\n第二句", LocalModelReply.clean("\n 第一句 \n\n小鱼：第二句\n  \n", "小鱼"))
    }

    @Test
    fun emptyInputGivesEmpty() {
        assertEquals("", LocalModelReply.clean("", "小鱼"))
        assertEquals("", LocalModelReply.clean("\"\"", "小鱼"))
    }
}
