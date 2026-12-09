package com.lianyu.ai.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserSelfProfileTest {

    private val footer = "\n以上是你早就知道的关于对方的事实，对方问起时要自然地回答，不要装作不知道。"

    @Test
    fun emptyProfileGivesNoPromptText() {
        assertEquals("", UserSelfProfile().toPromptText())
    }

    @Test
    fun blankFieldsAreIgnored() {
        assertEquals("", UserSelfProfile(name = " ", gender = "", age = "  ", body = "\n", note = " ").toPromptText())
    }

    @Test
    fun nameOnly() {
        assertEquals("【用户信息】\n姓名：小鱼$footer", UserSelfProfile(name = "小鱼").toPromptText())
    }

    @Test
    fun fullProfileKeepsFixedOrder() {
        val text = UserSelfProfile(
            name = "小鱼", gender = "女", age = "22", body = "身高165cm，偏瘦", note = "在读研究生，喜欢猫"
        ).toPromptText()
        assertEquals(
            "【用户信息】\n姓名：小鱼\n性别：女\n年龄：22\n体型：身高165cm，偏瘦\n补充说明：在读研究生，喜欢猫$footer",
            text
        )
    }

    @Test
    fun noOccupationOrCallNameLines() {
        val text = UserSelfProfile(name = "小鱼", note = "喜欢猫").toPromptText()
        assertFalse(text.contains("职业"))
        assertFalse(text.contains("称呼"))
        assertTrue(text.contains("补充说明：喜欢猫"))
    }

    @Test
    fun lengthLimitsMatchThePlan() {
        assertEquals(100, UserSelfProfile.BODY_MAX)
        assertEquals(500, UserSelfProfile.NOTE_MAX)
    }
}
