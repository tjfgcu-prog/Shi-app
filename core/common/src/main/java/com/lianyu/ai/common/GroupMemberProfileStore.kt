package com.lianyu.ai.common

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 群成员在某个群里的人设。建群时从单聊角色复制一份，之后和单聊互不影响。
 * 名字、头像、年龄仍然跟着单聊角色，不在这里存。空字符串表示未填。
 *
 * @param attitudeToUser 对用户的想法（群聊独有）
 */
@Serializable
data class GroupMemberProfile(
    val personality: String = "",
    val speakingStyle: String = "",
    val backstory: String = "",
    val systemPrompt: String = "",
    val attitudeToUser: String = ""
) {
    companion object {
        const val PERSONALITY_MAX = 500
        const val SPEAKING_STYLE_MAX = 200
        const val BACKSTORY_MAX = 500
        const val SYSTEM_PROMPT_MAX = 2000
        const val ATTITUDE_MAX = 300
    }
}

/** 群成员设定 DataStore 的单一实例（同一个文件只能有一个 DataStore）。 */
private object GroupMemberProfileDataStoreProvider {
    private const val NAME = "group_member_profiles"

    private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = NAME)

    // 包一层容错（见 withIoRetry）：文件第一次创建的瞬间读写撞在一起不会再让 App 闪退
    @Volatile
    private var instance: DataStore<Preferences>? = null

    fun get(context: Context): DataStore<Preferences> =
        instance ?: synchronized(this) {
            instance ?: context.applicationContext.dataStore.withIoRetry().also { instance = it }
        }
}

/**
 * 群成员设定存储：DataStore 里存一份 JSON，结构是 群 id → (角色 id → 设定)。
 * 群聊读它来生成提示词，群详情页改它，备份导出导入整份带上。
 */
class GroupMemberProfileStore(context: Context) {

    private val dataStore = GroupMemberProfileDataStoreProvider.get(context)
    private val json = Json { ignoreUnknownKeys = true }

    private companion object {
        private val PROFILES_KEY = stringPreferencesKey("group_member_profiles")
    }

    private fun decode(raw: String?): Map<Long, Map<Long, GroupMemberProfile>> =
        if (raw == null) emptyMap()
        else runCatching { json.decodeFromString<Map<Long, Map<Long, GroupMemberProfile>>>(raw) }.getOrElse { emptyMap() }

    private fun encode(map: Map<Long, Map<Long, GroupMemberProfile>>): String = json.encodeToString(map)

    /** 某个群所有成员的设定（角色 id → 设定），随修改实时更新。 */
    fun groupFlow(groupId: Long): Flow<Map<Long, GroupMemberProfile>> =
        dataStore.data.map { decode(it[PROFILES_KEY])[groupId] ?: emptyMap() }

    suspend fun get(groupId: Long, companionId: Long): GroupMemberProfile? =
        groupFlow(groupId).first()[companionId]

    /**
     * 取这个群里该成员的设定；还没有就用 [source]（单聊角色当前的设定）建一份存下来再返回。
     * 建群时会先复制好；这里是给"功能上线前就已经存在的群"兜底，第一次用到时复制。
     */
    suspend fun getOrCopy(groupId: Long, companionId: Long, source: GroupMemberProfile): GroupMemberProfile {
        var result = source
        dataStore.edit { prefs ->
            val all = decode(prefs[PROFILES_KEY]).toMutableMap()
            val group = (all[groupId] ?: emptyMap()).toMutableMap()
            val existing = group[companionId]
            if (existing != null) {
                result = existing
            } else {
                group[companionId] = source
                all[groupId] = group
                prefs[PROFILES_KEY] = encode(all)
            }
        }
        return result
    }

    /** 保存（覆盖）某个成员在某个群里的设定。 */
    suspend fun save(groupId: Long, companionId: Long, profile: GroupMemberProfile) {
        dataStore.edit { prefs ->
            val all = decode(prefs[PROFILES_KEY]).toMutableMap()
            val group = (all[groupId] ?: emptyMap()).toMutableMap()
            group[companionId] = profile
            all[groupId] = group
            prefs[PROFILES_KEY] = encode(all)
        }
    }

    /** 删除群时调用。 */
    suspend fun removeGroup(groupId: Long) {
        dataStore.edit { prefs ->
            val all = decode(prefs[PROFILES_KEY]).toMutableMap()
            if (all.remove(groupId) != null) prefs[PROFILES_KEY] = encode(all)
        }
    }

    /** 删除角色时调用：把它在所有群里的设定一并清掉。 */
    suspend fun removeCompanion(companionId: Long) {
        dataStore.edit { prefs ->
            val all = decode(prefs[PROFILES_KEY])
            if (all.values.none { it.containsKey(companionId) }) return@edit
            val cleaned = all.mapValues { (_, group) -> group - companionId }.filterValues { it.isNotEmpty() }
            prefs[PROFILES_KEY] = encode(cleaned)
        }
    }

    /** 备份导出：整份设定。 */
    suspend fun exportAll(): Map<Long, Map<Long, GroupMemberProfile>> =
        decode(dataStore.data.first()[PROFILES_KEY])

    /** 备份导入：整份替换（备份里没有的群一并清掉）。 */
    suspend fun replaceAll(all: Map<Long, Map<Long, GroupMemberProfile>>) {
        dataStore.edit { prefs -> prefs[PROFILES_KEY] = encode(all) }
    }
}
