package com.lianyu.ai.feature.backup

import android.content.Context
import com.lianyu.ai.common.DeviceIdProvider
import com.lianyu.ai.common.GroupMemberProfileStore
import com.lianyu.ai.database.AppDatabase
import com.lianyu.ai.database.model.ChatMessage
import com.lianyu.ai.database.model.GroupMessage
import com.lianyu.ai.database.repository.ChatMessageCrypto
import com.lianyu.ai.database.repository.UserRepository
import com.lianyu.ai.domain.MemoryProvider
import com.lianyu.ai.domain.RoleplayProvider
import com.lianyu.ai.domain.ServiceRegistry
import com.lianyu.ai.domain.SummaryProvider
import com.lianyu.ai.domain.SummaryScope
import com.lianyu.ai.feature.backup.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 数据导出服务 — 读取全部用户数据，解密后组装为 [BackupData]。
 */
class BackupExportService(private val context: Context) {

    private val db = AppDatabase.getDatabase(context)
    private val deviceId = DeviceIdProvider.getDeviceId(context)

    suspend fun export(): BackupData = withContext(Dispatchers.IO) {
        val companions = db.companionDao().getAllCompanionsSync().map { it.toSnapshot() }
        val chatMessages = mutableListOf<ChatMessageSnapshot>()
        val chatGroups = db.chatGroupDao().getAllGroupsSync().map { it.toSnapshot() }
        val groupMessages = mutableListOf<GroupMessageSnapshot>()

        
        val tokenUsages = db.tokenUsageDao().getAllUsageSync(deviceId).map { it.toSnapshot() }

        // 读取每条 companion 的聊天消息（已解密）
        for (c in companions) {
            val raw = db.chatMessageDao().getMessagesForCompanionSync(c.id)
            chatMessages.addAll(raw.map { ChatMessageCrypto.decryptFromStorage(it).toSnapshot() })
        }

        // 读取每个 group 的群聊消息（已解密）
        for (g in chatGroups) {
            val raw = db.groupMessageDao().getMessagesForGroupSync(g.id)
            groupMessages.addAll(raw.map { ChatMessageCrypto.decryptFromStorage(it).toSnapshot() })
        }

        // 新增数据：我的信息、各角色的"这个角色眼中的我"、摘要（单聊和群聊）、群成员设定、角色扮演设置、长期记忆、世界书
        val userRepository = ServiceRegistry.get(UserRepository::class.java) ?: UserRepository(context)
        val memoryProvider = ServiceRegistry.get(MemoryProvider::class.java)
        val summaryProvider = ServiceRegistry.get(SummaryProvider::class.java)
        val chatDetailStore = ChatDetailBackupStore(context)
        val roleplayById = chatDetailStore.readRoleplay(companions.map { it.id })
        val companionExtras = companions.map { c ->
            CompanionExtraSnapshot(
                companionId = c.id,
                selfViewEnabled = userRepository.isCompanionSelfViewEnabled(c.id),
                selfViewNote = userRepository.getCompanionSelfNote(c.id),
                summary = summaryProvider?.getSummary(SummaryScope.COMPANION, c.id).orEmpty(),
                roleplay = roleplayById[c.id]
            )
        }
        // 记忆模块没注册（取不到）时整项留空，导入时就不会动现有记忆
        val memories = memoryProvider?.let { provider ->
            buildList {
                companions.forEach { c ->
                    val itemsJson = provider.exportMemories(companionId = c.id, groupId = null)
                    if (itemsJson.isNotEmpty()) add(MemorySnapshot(companionId = c.id, itemsJson = itemsJson))
                }
                chatGroups.forEach { g ->
                    val itemsJson = provider.exportMemories(companionId = null, groupId = g.id)
                    if (itemsJson.isNotEmpty()) add(MemorySnapshot(groupId = g.id, itemsJson = itemsJson))
                }
            }
        }
        val worldBookJson = ServiceRegistry.get(RoleplayProvider::class.java)?.exportWorldBookJson()
        val groupMemberProfiles = GroupMemberProfileStore(context).exportAll().flatMap { (groupId, members) ->
            members.map { (companionId, p) ->
                GroupMemberProfileSnapshot(
                    groupId = groupId, companionId = companionId,
                    personality = p.personality, speakingStyle = p.speakingStyle, backstory = p.backstory,
                    systemPrompt = p.systemPrompt, attitudeToUser = p.attitudeToUser
                )
            }
        }
        // 摘要模块没注册（取不到）时整项留空，导入时就不会动现有群摘要
        val groupSummaries = summaryProvider?.let { provider ->
            chatGroups.mapNotNull { g ->
                val summary = provider.getSummary(SummaryScope.GROUP, g.id)
                if (summary.isBlank()) null else GroupSummarySnapshot(groupId = g.id, summary = summary)
            }
        }
        
        BackupData(
            exportedAt = System.currentTimeMillis(),
            appVersion = context.packageManager
                .getPackageInfo(context.packageName, 0).versionName ?: "unknown",
            companions = companions,
            chatMessages = chatMessages,
            chatGroups = chatGroups,
            groupMessages = groupMessages,
            
            
            tokenUsages = tokenUsages,
            selfProfile = userRepository.getSelfProfile(),
            companionExtras = companionExtras,
            memories = memories,
            worldBookJson = worldBookJson,
            groupSummaries = groupSummaries,
            groupMemberProfiles = groupMemberProfiles
        )
    }
}

// --- Entity → Snapshot 映射扩展 ---

private fun com.lianyu.ai.database.model.CompanionEntity.toSnapshot() = CompanionSnapshot(
    id = id, name = name, avatarUrl = avatarUrl, age = age,
    personality = personality, backstory = backstory, speakingStyle = speakingStyle,
    tags = tags, rawPrompt = rawPrompt, systemPrompt = systemPrompt,
    intimacy = intimacy, createdAt = createdAt, updatedAt = updatedAt
)

private fun ChatMessage.toSnapshot() = ChatMessageSnapshot(
    id = id, companionId = companionId, content = content, isFromUser = isFromUser,
    timestamp = timestamp, type = type.name, searchContent = searchContent,
    fileFormat = fileFormat.name, linkString = linkString
)

private fun com.lianyu.ai.database.model.ChatGroup.toSnapshot() = ChatGroupSnapshot(
    id = id, name = name, avatarUrl = avatarUrl, companionIds = companionIds,
    createdAt = createdAt, updatedAt = updatedAt
)

private fun GroupMessage.toSnapshot() = GroupMessageSnapshot(
    id = id, groupId = groupId, companionId = companionId, content = content,
    timestamp = timestamp, searchContent = searchContent,
    fileFormat = fileFormat.name, linkString = linkString
)





private fun com.lianyu.ai.database.model.TokenUsage.toSnapshot() = TokenUsageSnapshot(
    id = id, companionId = companionId, date = date, inputTokens = inputTokens,
    outputTokens = outputTokens, totalTokens = totalTokens, requestCount = requestCount,
    timestamp = timestamp, deviceId = deviceId
)
