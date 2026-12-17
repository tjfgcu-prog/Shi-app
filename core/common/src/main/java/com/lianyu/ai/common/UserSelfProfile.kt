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
     * 注入提示词的文本；全空返回空串。字段全部读自「我的信息」，没填的不写。
     * 每项都带"对方"二字，并先声明这是对方的信息、不是你的：小模型容易把"姓名：清月"当成自己的名字。
     */
    fun toPromptText(): String {
        val lines = buildList {
            if (name.isNotBlank()) add("对方姓名：$name")
            if (gender.isNotBlank()) add("对方性别：${genderText()}")
            if (age.isNotBlank()) add("对方年龄：$age")
            if (body.isNotBlank()) add("对方体型：$body")
            if (note.isNotBlank()) add("对方补充说明：$note")
        }
        return if (lines.isEmpty()) "" else
            "【对方的信息】\n以下是跟你聊天的人（对方）的信息，不是你的：\n" + lines.joinToString("\n") +
                "\n以上是你早就知道的关于对方的事实，对方问起时要自然地回答，不要装作不知道。"
    }

    /**
     * 本地模型最后指令行用的精简版（姓名、性别、年龄）；这三项都没填返回空串。
     * 小模型更看重靠近末尾的内容，完整信息在系统提示词里，这里在末尾再提醒一遍。
     */
    fun toBriefText(): String {
        val parts = buildList {
            if (name.isNotBlank()) add(name.trim())
            if (gender.isNotBlank()) add(genderText())
            if (age.isNotBlank()) {
                val a = age.trim()
                add(if (a.all { it.isDigit() }) "${a}岁" else a)
            }
        }
        return if (parts.isEmpty()) "" else "（跟你聊天的人：${parts.joinToString("，")}）"
    }

    /** 性别"男/女"写成"男生/女生"，"其他"照原样写。 */
    private fun genderText(): String = when (gender.trim()) {
        "男" -> "男生"
        "女" -> "女生"
        else -> gender.trim()
    }

    companion object {
        const val BODY_MAX = 100
        const val NOTE_MAX = 500
    }
}
