package com.lianyu.ai.feature.backup.model

import com.lianyu.ai.common.UserSelfProfile

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 导出/导入数据根容器。
 *
 * 所有加密字段在导出时已解密为明文，导入后由 [BackupImportService] 重新加密存储。
 *
 * @param version 格式版本号，用于向后兼容
 * @param exportedAt 导出时间戳 (epoch millis)
 * @param appVersion 导出来源的 app versionName
 * @param companions 陪聊对象
 * @param chatMessages 一对一聊天消息（已解密）
 * @param chatGroups 群聊定义
 * @param groupMessages 群聊消息（已解密）


 * @param tokenUsages Token 使用统计
 * @param selfProfile 我的信息（null 表示备份里没有，导入时不改动）
 * @param companionExtras 各角色的"这个角色眼中的我"、摘要、角色扮演设置（null 同上）
 * @param groupSummaries 各群聊的摘要（null 同上）
 * @param groupMemberProfiles 各群聊里每个成员的设定（null 同上）
 * @param memories 各角色/群聊的长期记忆（null 同上）
 * @param worldBookJson 世界书全部条目的 JSON 文本（null 同上）
 */
@Serializable
data class BackupData(
    val version: Int = 1,
    val exportedAt: Long,
    val appVersion: String,
    val companions: List<CompanionSnapshot>,
    val chatMessages: List<ChatMessageSnapshot>,
    val chatGroups: List<ChatGroupSnapshot>,
    val groupMessages: List<GroupMessageSnapshot>,

    
    val tokenUsages: List<TokenUsageSnapshot>,
    val selfProfile: UserSelfProfile? = null,
    val companionExtras: List<CompanionExtraSnapshot>? = null,
    val memories: List<MemorySnapshot>? = null,
    val worldBookJson: String? = null,
    val groupSummaries: List<GroupSummarySnapshot>? = null,
    val groupMemberProfiles: List<GroupMemberProfileSnapshot>? = null
)

@Serializable
data class CompanionSnapshot(
    val id: Long,
    val name: String,
    val avatarUrl: String? = null,
    val age: Int? = null,
    val personality: String,
    val backstory: String? = null,
    val speakingStyle: String? = null,
    val tags: String? = null,
    val rawPrompt: String? = null,
    val systemPrompt: String? = null,
    val intimacy: Int = 0,
    val createdAt: Long,
    val updatedAt: Long
)

@Serializable
data class ChatMessageSnapshot(
    val id: Long,
    val companionId: Long,
    val content: String,
    val isFromUser: Boolean,
    val timestamp: Long,
    val type: String = "TEXT",
    val searchContent: String = "",
    val fileFormat: String = "TEXT",
    val linkString: String = ""
)

@Serializable
data class ChatGroupSnapshot(
    val id: Long,
    val name: String,
    val avatarUrl: String? = null,
    val companionIds: String,
    val createdAt: Long,
    val updatedAt: Long
)

@Serializable
data class GroupMessageSnapshot(
    val id: Long,
    val groupId: Long,
    val companionId: Long,
    val content: String,
    val timestamp: Long,
    val searchContent: String = "",
    val fileFormat: String = "TEXT",
    val linkString: String = ""
)





@Serializable
data class TokenUsageSnapshot(
    val id: Long,
    val companionId: Long,
    val date: String,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val totalTokens: Long = 0,
    val requestCount: Int = 0,
    val timestamp: Long,
    val deviceId: String = ""
)

/** 单个角色的新增数据："这个角色眼中的我"、摘要、角色扮演设置。 */
@Serializable
data class CompanionExtraSnapshot(
    val companionId: Long,
    // "这个角色眼中的我"：开关 + 该角色自己的补充说明
    val selfViewEnabled: Boolean = false,
    val selfViewNote: String = "",
    // 备份文件里沿用 storySummary 这个名字，旧备份里的摘要照样能恢复
    @SerialName("storySummary") val summary: String = "",
    /** null 表示备份里没有（旧备份），导入时不改动 */
    val roleplay: RoleplaySettingsSnapshot? = null
)

/** 某个群里某个成员的设定（建群时从单聊复制，之后独立）。 */
@Serializable
data class GroupMemberProfileSnapshot(
    val groupId: Long,
    val companionId: Long,
    val personality: String = "",
    val speakingStyle: String = "",
    val backstory: String = "",
    val systemPrompt: String = "",
    val attitudeToUser: String = ""
)

/** 单个群聊的摘要（每个群一份）。 */
@Serializable
data class GroupSummarySnapshot(
    val groupId: Long,
    val summary: String
)

/** 角色扮演设置，字段含义与聊天详情设置里的同名项一致。 */
@Serializable
data class RoleplaySettingsSnapshot(
    val roleplayMode: Boolean = false,
    val romanceRatio: Int = 5,
    val replyLength: Int = 1,
    val stateCard: String = ""
)

/**
 * 某个角色或群聊的记忆。[companionId] 与 [groupId] 二选一。
 * [itemsJson] 由记忆模块生成并解析（不含向量，导入时重新计算），这里只当文本存放。
 */
@Serializable
data class MemorySnapshot(
    val companionId: Long? = null,
    val groupId: Long? = null,
    val itemsJson: String
)
