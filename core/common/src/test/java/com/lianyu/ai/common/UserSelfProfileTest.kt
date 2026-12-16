package com.lianyu.ai.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserSelfProfileTest {

    private val header = "【和你聊天的人（用户）的资料】\n"
    private val footer = "\n以上都是对方的资料，不是你自己的。这些你早就知道，" +
        "对方问起自己的名字、年龄、身高、性别、长相时，要按这些如实回答，不要装作不知道。"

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
        assertEquals(
            header + "对方的名字：小鱼（这是对方的名字，不是你的名字）$footer",
            UserSelfProfile(name = "小鱼").toPromptText()
        )
    }

    @Test
    fun fullProfileKeepsFixedOrder() {
        val text = UserSelfProfile(
            name = "小鱼", gender = "女", age = "22", body = "身高165cm，偏瘦", note = "在读研究生，喜欢猫"
        ).toPromptText()
        assertEquals(
            header +
                "对方的名字：小鱼（这是对方的名字，不是你的名字）\n" +
                "对方的性别：女生\n" +
                "对方的年龄：22岁\n" +
                "对方的体型外貌（身高等都在里面）：身高165cm，偏瘦\n" +
                "对方的补充说明：在读研究生，喜欢猫" + footer,
            text
        )
    }

    @Test
    fun ageWithTextIsKeptAsWritten() {
        val text = UserSelfProfile(age = "二十出头").toPromptText()
        assertTrue(text.contains("对方的年龄：二十出头"))
    }

    @Test
    fun noOccupationOrCallNameLines() {
        val text = UserSelfProfile(name = "小鱼", note = "喜欢猫").toPromptText()
        assertFalse(text.contains("职业"))
        assertFalse(text.contains("称呼"))
        assertTrue(text.contains("对方的补充说明：喜欢猫"))
    }

    @Test
    fun lengthLimitsMatchThePlan() {
        assertEquals(100, UserSelfProfile.BODY_MAX)
        assertEquals(500, UserSelfProfile.NOTE_MAX)
    }

    private val full = UserSelfProfile(
        name = "清月", gender = "女", age = "20", body = "178，身材高挑，清冷御姐", note = ""
    )

    @Test
    fun askHintIsEmptyWhenNotAskingAboutTheUser() {
        assertEquals("", full.askHint("你好呀"))
        assertEquals("", full.askHint("你叫什么名字"))
        assertEquals("", full.askHint("你知道我今天过得怎么样"))
        assertEquals("", full.askHint(""))
    }

    @Test
    fun askHintForName() {
        val hint = full.askHint("你知道我叫什么吗")
        assertTrue(hint.contains("用户叫清月"))
        assertFalse(hint.contains("20岁"))
    }

    @Test
    fun askHintForAge() {
        val hint = full.askHint("你知道我多少岁吗")
        assertTrue(hint.contains("用户今年20岁"))
        assertFalse(hint.contains("用户叫清月"))
    }

    @Test
    fun askHintForHeightPicksTheNumberOutOfBody() {
        val hint = full.askHint("你知道我多高吗")
        assertTrue(hint.contains("用户身高178厘米"))
        assertTrue(hint.contains("178，身材高挑，清冷御姐"))
    }

    @Test
    fun askHintForGender() {
        assertTrue(full.askHint("我是男生还是女生呀").contains("用户是女生"))
        assertTrue(full.askHint("你猜猜我是男生还是女生").contains("用户是女生"))
    }

    @Test
    fun askHintForEverythingWhenAskedGenerally() {
        val hint = full.askHint("你了解我吗")
        assertTrue(hint.contains("用户叫清月"))
        assertTrue(hint.contains("用户今年20岁"))
        assertTrue(hint.contains("用户是女生"))
    }

    @Test
    fun askHintSaysUnknownInsteadOfLettingTheModelInvent() {
        val hint = UserSelfProfile(name = "清月").askHint("你知道我多少岁吗")
        assertTrue(hint.contains("没告诉过你"))
        assertTrue(hint.contains("年龄"))
        assertFalse(hint.contains("用户今年"))
        assertFalse(hint.contains("他"))
    }

    @Test
    fun weightIsNotTakenAsHeight() {
        val hint = UserSelfProfile(body = "170斤，偏胖").askHint("你知道我多高吗")
        assertFalse(hint.contains("用户身高"))
        assertTrue(hint.contains("170斤，偏胖"))
    }

    @Test
    fun heightAfterLabelIsFound() {
        val hint = UserSelfProfile(body = "体重50kg，身高 165cm").askHint("我身高多少")
        assertTrue(hint.contains("用户身高165厘米"))
    }
}
