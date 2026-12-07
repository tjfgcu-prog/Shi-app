package com.lianyu.ai.feature.backup

import android.content.Context
import androidx.room.withTransaction
import com.lianyu.ai.common.DeviceIdProvider
import com.lianyu.ai.common.GroupMemberProfile
import com.lianyu.ai.common.GroupMemberProfileStore
import com.lianyu.ai.database.AppDatabase
import com.lianyu.ai.database.model.*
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
 * 数据导入服务 — 清空现有数据，将 [BackupData] 写入数据库并重新加密。
 *
 * 导入策略：替换模式 — 先清空所有相关表，再按序插入。

 
 */
class BackupImportService(private val context: Context) {

    private val db = AppDatabase.getDatabase(context)
    private val deviceId = DeviceIdProvider.getDeviceId(context)

    suspend fun import(data: BackupData): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            // [R3 FIX] 整个清空+插入序列包在单一 Room 事务里：
            // 原实现中途失败会留下半清半填的库，无回滚。事务保证原子性——要么全成功，要么全回滚。
            val oldCompanionIds = db.companionDao().getAllCompanionsSync().map { it.id }
            val oldGroupIds = db.chatGroupDao().getAllGroupsSync().map { it.id }
            db.withTransaction {
                // 1. 清空（先删子表，再删父表）
                db.groupMessageDao().let { dao ->
                    data.chatGroups.forEach { dao.deleteMessagesForGroup(it.id) }
                }
                db.chatMessageDao().let { dao ->
                    data.companions.forEach { dao.deleteMessagesForCompanion(it.id) }
                }
                // 兜底清空（处理不在导入数据中的残留记录）

                
                db.tokenUsageDao().deleteAll(deviceId)
                db.groupMessageDao().let { dao ->
                    db.chatGroupDao().getAllGroupsSync().forEach { dao.deleteMessagesForGroup(it.id) }
                }
                db.chatMessageDao().let { dao ->
                    db.companionDao().getAllCompanionsSync().forEach { dao.deleteMessagesForCompanion(it.id) }
                }
                db.chatGroupDao().getAllGroupsSync().forEach { db.chatGroupDao().deleteGroup(it) }
                db.companionDao().getAllCompanionsSync().forEach { db.companionDao().deleteCompanion(it) }

                // 2. 插入（先插父表，再插子表）
                data.companions.forEach { s ->
                    db.companionDao().insertCompanion(
                        CompanionEntity(
                            id = s.id, name = s.name, avatarUrl = s.avatarUrl, age = s.age,
                            personality = s.personality, backstory = s.backstory,
                            speakingStyle = s.speakingStyle, tags = s.tags,
                            rawPrompt = s.rawPrompt, systemPrompt = s.systemPrompt,
                            intimacy = s.intimacy, createdAt = s.createdAt,
                            updatedAt = s.updatedAt
                        )
                    )
                }

                data.chatGroups.forEach { s ->
                    db.chatGroupDao().insertGroup(
                        ChatGroup(
                            id = s.id, name = s.name, avatarUrl = s.avatarUrl,
                            companionIds = s.companionIds, createdAt = s.createdAt,
                            updatedAt = s.updatedAt
                        )
                    )
                }

                data.chatMessages.forEach { s ->
                    val msg = ChatMessage(
                        id = s.id, companionId = s.companionId, content = s.content,
                        isFromUser = s.isFromUser, timestamp = s.timestamp,
                        type = safeEnum<MessageType>(s.type),
                        searchContent = s.searchContent.ifEmpty { s.content },
                        fileFormat = safeEnum<FileFormat>(s.fileFormat),
                        linkString = s.linkString
                    )
                    db.chatMessageDao().insertMessage(ChatMessageCrypto.encryptForStorage(msg))
                }

                data.groupMessages.forEach { s ->
                    val msg = GroupMessage(
                        id = s.id, groupId = s.groupId, companionId = s.companionId,
                        content = s.content, timestamp = s.timestamp,
                        searchContent = s.searchContent.ifEmpty { s.content },
                        fileFormat = safeEnum<FileFormat>(s.fileFormat),
                        linkString = s.linkString
                    )
                    db.groupMessageDao().insertMessage(ChatMessageCrypto.encryptForStorage(msg))
                }

                

                data.tokenUsages.forEach { s ->
                    db.tokenUsageDao().insert(
                        TokenUsage(
                            id = s.id, companionId = s.companionId, date = s.date,
                            inputTokens = s.inputTokens, outputTokens = s.outputTokens,
                            totalTokens = s.totalTokens, requestCount = s.requestCount,
                            timestamp = s.timestamp, deviceId = deviceId
                        )
                    )
                }
            }
            restoreExtras(data, oldCompanionIds, oldGroupIds)
        }
    }

    /** 恢复新增数据。备份里没有的项（旧备份）不改动现有数据。 */
    private suspend fun restoreExtras(data: BackupData, oldCompanionIds: List<Long>, oldGroupIds: List<Long>) {
        val userRepository = ServiceRegistry.get(UserRepository::class.java) ?: UserRepository(context)
        val memoryProvider = ServiceRegistry.get(MemoryProvider::class.java)
        val summaryProvider = ServiceRegistry.get(SummaryProvider::class.java)

        data.selfProfile?.let { userRepository.updateSelfProfile(it) }
        restoreMemories(data, oldCompanionIds, oldGroupIds, memoryProvider)
        data.worldBookJson?.let { ServiceRegistry.get(RoleplayProvider::class.java)?.replaceWorldBookJson(it) }
        restoreGroupSummaries(data, oldGroupIds, summaryProvider)
        restoreGroupMemberProfiles(data)

        val extras = data.companionExtras ?: return
        val extraById = extras.associateBy { it.companionId }
        val newIds = data.companions.map { it.id }

        // 备份里没有的旧角色：清掉它们的"这个角色眼中的我"和摘要，避免残留
        (oldCompanionIds - newIds.toSet()).forEach { id ->
            userRepository.clearCompanionSelfProfile(id)
            summaryProvider?.clear(SummaryScope.COMPANION, id)
        }
        // 备份里的角色：按备份覆盖
        newIds.forEach { id ->
            val extra = extraById[id]
            userRepository.setCompanionSelfViewEnabled(id, extra?.selfViewEnabled ?: false)
            userRepository.setCompanionSelfNote(id, extra?.selfViewNote.orEmpty())
            summaryProvider?.clear(SummaryScope.COMPANION, id)
            if (extra != null && extra.summary.isNotBlank()) {
                summaryProvider?.setSummary(SummaryScope.COMPANION, id, extra.summary)
            }
        }
        ChatDetailBackupStore(context).apply(
            allIds = oldCompanionIds + newIds,
            roleplay = if (extras.any { it.roleplay != null }) {
                extras.mapNotNull { e -> e.roleplay?.let { e.companionId to it } }.toMap()
            } else null
        )
    }

    /** 恢复群成员设定。备份里没有这一项（旧备份）时不改动；有的话整份按备份替换。 */
    private suspend fun restoreGroupMemberProfiles(data: BackupData) {
        val snapshots = data.groupMemberProfiles ?: return
        val all = snapshots.groupBy { it.groupId }.mapValues { (_, list) ->
            list.associate { s ->
                s.companionId to GroupMemberProfile(
                    personality = s.personality, speakingStyle = s.speakingStyle, backstory = s.backstory,
                    systemPrompt = s.systemPrompt, attitudeToUser = s.attitudeToUser
                )
            }
        }
        GroupMemberProfileStore(context).replaceAll(all)
    }

    /** 恢复群聊摘要。备份里没有这一项（旧备份）时不改动现有摘要；有的话按备份替换。 */
    private suspend fun restoreGroupSummaries(
        data: BackupData,
        oldGroupIds: List<Long>,
        summaryProvider: SummaryProvider?
    ) {
        val snapshots = data.groupSummaries ?: return
        val provider = summaryProvider ?: return
        val byGroup = snapshots.associateBy { it.groupId }
        val newGroupIds = data.chatGroups.map { it.id }
        // 备份里没有的旧群聊：清掉摘要，避免残留
        (oldGroupIds - newGroupIds.toSet()).forEach { provider.clear(SummaryScope.GROUP, it) }
        // 备份里的群聊：有摘要的按备份替换，没有的清空
        newGroupIds.forEach { id ->
            provider.clear(SummaryScope.GROUP, id)
            byGroup[id]?.summary?.takeIf { it.isNotBlank() }?.let { provider.setSummary(SummaryScope.GROUP, id, it) }
        }
    }

    /** 恢复长期记忆。备份里没有这一项（旧备份）时不改动现有记忆；有的话按备份替换。 */
    private suspend fun restoreMemories(
        data: BackupData,
        oldCompanionIds: List<Long>,
        oldGroupIds: List<Long>,
        memoryProvider: MemoryProvider?
    ) {
        val memories = data.memories ?: return
        val provider = memoryProvider ?: return
        val companionItems = memories.filter { it.companionId != null }.associateBy { it.companionId }
        val groupItems = memories.filter { it.groupId != null }.associateBy { it.groupId }
        val newCompanionIds = data.companions.map { it.id }
        val newGroupIds = data.chatGroups.map { it.id }

        // 备份里没有的旧角色/群聊：清掉记忆，避免残留
        (oldCompanionIds - newCompanionIds.toSet()).forEach { provider.deleteCompanionMemories(it) }
        (oldGroupIds - newGroupIds.toSet()).forEach { provider.deleteGroupMemories(it) }
        // 备份里的角色/群聊：有记忆的按备份替换，没有的清空
        newCompanionIds.forEach { id ->
            val snapshot = companionItems[id]
            if (snapshot != null) provider.importMemories(companionId = id, groupId = null, json = snapshot.itemsJson)
            else provider.deleteCompanionMemories(id)
        }
        newGroupIds.forEach { id ->
            val snapshot = groupItems[id]
            if (snapshot != null) provider.importMemories(companionId = null, groupId = id, json = snapshot.itemsJson)
            else provider.deleteGroupMemories(id)
        }
    }
    
    /** 安全枚举解析：无效值回退到默认 */
    private inline fun <reified T : Enum<T>> safeEnum(name: String): T {
        return try { enumValueOf<T>(name) }
        catch (_: Exception) { enumValues<T>().first() }
    }
}
