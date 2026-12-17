package com.lianyu.ai.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserSelfProfileTest {

    private val header = "【对方的信息】\n以下是跟你聊天的人（对方）的信息，不是你的："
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
        assertEquals("$header\n对方姓名：小鱼$footer", UserSelfProfile(name = "小鱼").toPromptText())
    }

    @Test
    fun fullProfileKeepsFixedOrder() {
        val text = UserSelfProfile(
            name = "小鱼", gender = "女", age = "22", body = "身高165cm，偏瘦", note = "在读研究生，喜欢猫"
        ).toPromptText()
        assertEquals(
            "$header\n对方姓名：小鱼\n对方性别：女生\n对方年龄：22\n对方体型：身高165cm，偏瘦\n对方补充说明：在读研究生，喜欢猫$footer",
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
    fun genderIsWrittenAsBoyOrGirlAndOtherStaysAsIs() {
        assertTrue(UserSelfProfile(gender = "男").toPromptText().contains("对方性别：男生"))
        assertTrue(UserSelfProfile(gender = "女").toPromptText().contains("对方性别：女生"))
        assertTrue(UserSelfProfile(gender = "其他").toPromptText().contains("对方性别：其他"))
    }

    @Test
    fun briefTextHasNameGenderAndAgeOnly() {
        val text = UserSelfProfile(name = "清月", gender = "女", age = "20", body = "178", note = "喜欢猫").toBriefText()
        assertEquals("（跟你聊天的人：清月，女生，20岁）", text)
    }

    @Test
    fun briefTextSkipsBlankFieldsAndIsEmptyWhenNothingFilled() {
        assertEquals("（跟你聊天的人：女生）", UserSelfProfile(gender = "女").toBriefText())
        assertEquals("", UserSelfProfile(body = "178", note = "喜欢猫").toBriefText())
    }

    @Test
    fun lengthLimitsMatchThePlan() {
        assertEquals(100, UserSelfProfile.BODY_MAX)
        assertEquals(500, UserSelfProfile.NOTE_MAX)
    }
}
