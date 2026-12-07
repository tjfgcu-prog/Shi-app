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
    /** 注入提示词的文本；全空返回空串。 */
    fun toPromptText(): String {
        val lines = buildList {
            if (name.isNotBlank()) add("姓名：$name")
            if (gender.isNotBlank()) add("性别：$gender")
            if (age.isNotBlank()) add("年龄：$age")
            if (body.isNotBlank()) add("体型：$body")
            if (note.isNotBlank()) add("补充说明：$note")
        }
        return if (lines.isEmpty()) "" else
            "【用户信息】\n" + lines.joinToString("\n") +
                "\n以上是你早就知道的关于对方的事实，对方问起时要自然地回答，不要装作不知道。"
    }

    companion object {
        const val BODY_MAX = 100
        const val NOTE_MAX = 500
    }
}
