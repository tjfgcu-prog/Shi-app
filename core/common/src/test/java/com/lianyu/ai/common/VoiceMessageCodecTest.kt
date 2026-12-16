package com.lianyu.ai.common

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceMessageCodecTest {

    @Test
    fun plainTextOfVoiceMessageIsJustTheSpokenText() {
        val content = VoiceMessageCodec.encode(5, "（愣了一秒）你好呀～")
        assertEquals("（愣了一秒）你好呀～", VoiceMessageCodec.plainText(content))
    }

    @Test
    fun plainTextOfOrdinaryMessageIsUntouched() {
        assertEquals("你好呀", VoiceMessageCodec.plainText("你好呀"))
        assertEquals("", VoiceMessageCodec.plainText(""))
    }

    @Test
    fun plainTextWithoutSeparatorDropsTheDurationPrefix() {
        assertEquals("你好呀", VoiceMessageCodec.plainText("[语音] 5\"你好呀"))
    }

    @Test
    fun plainTextOfVoiceMessageWithoutTextIsEmpty() {
        assertEquals("", VoiceMessageCodec.plainText(VoiceMessageCodec.encode(3, "")))
    }
}
