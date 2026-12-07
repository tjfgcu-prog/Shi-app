package com.lianyu.ai.database.model

import com.lianyu.ai.common.GroupMemberProfile

/** 单聊角色当前的设定，作为群成员设定的初始值（建群时复制）。 */
fun CompanionEntity.toGroupMemberProfile(): GroupMemberProfile = GroupMemberProfile(
    personality = personality,
    speakingStyle = speakingStyle.orEmpty(),
    backstory = backstory.orEmpty(),
    systemPrompt = systemPrompt.orEmpty()
)

/**
 * 群聊里使用的角色：名字、头像、年龄跟着单聊角色，
 * 性格、说话风格、背景、系统提示词换成这个群里单独存的那份。
 */
fun CompanionEntity.withGroupProfile(profile: GroupMemberProfile): CompanionEntity = copy(
    personality = profile.personality,
    speakingStyle = profile.speakingStyle.ifBlank { null },
    backstory = profile.backstory.ifBlank { null },
    systemPrompt = profile.systemPrompt.ifBlank { null }
)
