package com.lianyu.ai.common

import kotlinx.serialization.Serializable

/**
 * 角色眼中的"我"。空字符串表示未填。
 *
 * 姓名就是「我」页里的聊天昵称；性别、年龄、体型、补充说明在「我的信息」页里填。
 * 原来的"职业/身份""希望被称呼为"已并入补充说明，不再单独存。
 */
@Serializable
data class UserSelfProfile(
    val name: String = "",
    val gender: String = "",
    val age: String = "",
    val body: String = "",
    val note: String = ""
) {
    /**
     * 注入提示词的文本；全空返回空串。
     *
     * 每一行都写明"这是对方的"：小模型看到「姓名：清月」这种字段表，
     * 容易当成是自己（角色）的设定，把用户的名字、年龄说成自己的。
     */
    fun toPromptText(): String {
        val lines = buildList {
            if (name.isNotBlank()) add("对方的名字：${name.trim()}（这是对方的名字，不是你的名字）")
            if (gender.isNotBlank()) add("对方的性别：${genderText()}")
            if (age.isNotBlank()) add("对方的年龄：${ageText()}")
            if (body.isNotBlank()) add("对方的体型外貌（身高等都在里面）：${body.trim()}")
            if (note.isNotBlank()) add("对方的补充说明：${note.trim()}")
        }
        return if (lines.isEmpty()) "" else
            "【和你聊天的人（用户）的资料】\n" + lines.joinToString("\n") +
                "\n以上都是对方的资料，不是你自己的。这些你早就知道，" +
                "对方问起自己的名字、年龄、身高、性别、长相时，要按这些如实回答，不要装作不知道。"
    }

    /**
     * 用户这句话是在问"关于用户自己"的事（名字、年龄、性别、身高长相）时，
     * 返回一行紧贴在问题前面的提示，把答案直接摆出来；问的不是这些就返回空串。
     *
     * 小模型对放在提示词很前面的资料记不牢，容易答非所问、把资料说成自己的，或者干脆编一个。
     * 问到的项目没填时也会明说"你不知道"，免得它瞎编。
     */
    fun askHint(userText: String): String {
        if (userText.isBlank()) return ""
        val askName = ASK_NAME.containsMatchIn(userText)
        val askAge = ASK_AGE.containsMatchIn(userText)
        val askGender = ASK_GENDER.containsMatchIn(userText)
        val askBody = ASK_BODY.containsMatchIn(userText)
        val askAll = !(askName || askAge || askGender || askBody) && ASK_ALL.containsMatchIn(userText)
        if (!(askName || askAge || askGender || askBody || askAll)) return ""

        val known = mutableListOf<String>()
        val unknown = mutableListOf<String>()
        if (askName || askAll) {
            if (name.isNotBlank()) known.add("用户叫${name.trim()}") else unknown.add("名字")
        }
        if (askAge || askAll) {
            if (age.isNotBlank()) known.add("用户今年${ageText()}") else unknown.add("年龄")
        }
        if (askGender || askAll) {
            if (gender.isNotBlank()) known.add("用户是${genderText()}") else unknown.add("性别")
        }
        if (askBody || askAll) {
            if (body.isNotBlank()) {
                val h = heightCm()
                known.add(
                    if (h != null) "用户身高${h}厘米，体型外貌：${body.trim()}"
                    else "用户的体型外貌：${body.trim()}"
                )
            } else {
                unknown.add("身高长相")
            }
        }
        if (known.isEmpty() && unknown.isEmpty()) return ""

        return buildString {
            append("（提示：用户这是在问用户自己的事，不是在问你。")
            if (known.isNotEmpty()) append(known.joinToString("；")).append("。请据此如实回答，别说成是你自己的。")
            if (unknown.isNotEmpty()) append("用户没告诉过你对方的").append(unknown.joinToString("、")).append("，不要编，可以问问对方。")
            append("）")
        }
    }

    private fun genderText(): String = when (gender.trim()) {
        "男" -> "男生"
        "女" -> "女生"
        else -> gender.trim()
    }

    private fun ageText(): String {
        val a = age.trim()
        return if (a.isNotEmpty() && a.all { it.isDigit() }) "${a}岁" else a
    }

    /** 体型里写了身高就取出来（开头的 130~249 的数字，或"身高"后面的数字）；体重等数字不算。 */
    private fun heightCm(): String? {
        val b = body.trim()
        return HEIGHT_AT_START.find(b)?.groupValues?.get(1)
            ?: HEIGHT_AFTER_LABEL.find(b)?.groupValues?.get(1)
    }

    companion object {
        const val BODY_MAX = 100
        const val NOTE_MAX = 500

        private const val NOT_WEIGHT_OR_DATE = "(?!\\d)(?!\\s*(?:斤|kg|KG|公斤|岁|年|月|日))"
        private val HEIGHT_AT_START = Regex("^(1[3-9]\\d|2[0-4]\\d)$NOT_WEIGHT_OR_DATE")
        private val HEIGHT_AFTER_LABEL = Regex("身高\\s*[:：]?\\s*(1[3-9]\\d|2[0-4]\\d)$NOT_WEIGHT_OR_DATE")

        // 问的都得是"我"：避免把"你叫什么名字"（问角色自己）也当成问用户
        private val ASK_NAME = Regex("我叫(什么|啥)|我.{0,3}名字|我是谁|叫我什么|怎么称呼我|称呼我")
        private val ASK_AGE = Regex("我.{0,4}(多大|几岁|多少岁|年龄|岁数|年纪)")
        private val ASK_GENDER = Regex(
            "我是(男|女)(生|孩|的|性)|我是不是(男|女)|我.{0,3}性别|" +
                "(男生|男孩|男的|男性)还是(女生|女孩|女的|女性)|(女生|女孩|女的|女性)还是(男生|男孩|男的|男性)"
        )
        private val ASK_BODY = Regex(
            "我.{0,4}(多高|身高|个子|体型|身材|长什么样|长啥样|长得|长相|样子|外貌|外表)|" +
                "我(漂不漂亮|漂亮吗|好看吗|好不好看|美不美|美吗|帅不帅|帅吗)"
        )
        private val ASK_ALL = Regex(
            "我的(信息|资料)|关于我的?(事|情况|信息)|介绍(一下)?我|你(了解|认识)我吗|你(知道|记得)我(是谁|的事|多少)"
        )
    }
}
