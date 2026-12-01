package com.lianyu.ai.feature.backup

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.lianyu.ai.common.ChatDetailSettingsDataStoreProvider
import com.lianyu.ai.feature.backup.model.RoleplaySettingsSnapshot
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 读写聊天详情设置里需要备份的几项："摘要模式"开关和"角色扮演设置"。
 * 设置存在聊天详情设置的 DataStore 里（与 feature:chat 共用同一份），这里直接按 JSON 读写，
 * 只动下面列出的字段，其余设置项不动，避免依赖 feature:chat（与 feature:notification 的做法一致）。
 */
internal class ChatDetailBackupStore(context: Context) {
    private val dataStore = ChatDetailSettingsDataStoreProvider.get(context)
    private val json = Json { ignoreUnknownKeys = true }
    private val key = stringPreferencesKey("companion_chat_detail_settings_map")

    private fun decode(raw: String?): JsonObject =
        runCatching { raw?.let { json.parseToJsonElement(it) as? JsonObject } }.getOrNull()
            ?: JsonObject(emptyMap())

    private fun JsonObject.primitive(name: String): JsonPrimitive? = this[name] as? JsonPrimitive

    /** 读出已开启摘要模式的角色 ID。 */
    suspend fun readEnabledIds(): Set<Long> {
        val map = decode(dataStore.data.first()[key])
        return map.entries.mapNotNull { (id, value) ->
            val enabled = (value as? JsonObject)?.primitive("storyModeEnabled")?.booleanOrNull ?: false
            if (enabled) id.toLongOrNull() else null
        }.toSet()
    }

    /** 读出每个角色的角色扮演设置；没有保存过设置的角色按默认值算。 */
    suspend fun readRoleplay(companionIds: Collection<Long>): Map<Long, RoleplaySettingsSnapshot> {
        val map = decode(dataStore.data.first()[key])
        val defaults = RoleplaySettingsSnapshot()
        return companionIds.associateWith { id ->
            val entry = map[id.toString()] as? JsonObject ?: return@associateWith defaults
            RoleplaySettingsSnapshot(
                roleplayMode = entry.primitive("roleplayMode")?.booleanOrNull ?: defaults.roleplayMode,
                romanceRatio = entry.primitive("romanceRatio")?.intOrNull ?: defaults.romanceRatio,
                replyLength = entry.primitive("replyLength")?.intOrNull ?: defaults.replyLength,
                stateCard = entry.primitive("stateCard")?.contentOrNull ?: defaults.stateCard
            )
        }
    }

    /**
     * [allIds] 里在 [enabledIds] 中的摘要模式写成开，其余写成关；
     * [roleplay] 里有的角色写成备份里的角色扮演设置，其余角色写成默认值；其他设置项不动。
     * [roleplay] 为 null（旧备份）时不动角色扮演设置。
     */
    suspend fun apply(
        allIds: Collection<Long>,
        enabledIds: Set<Long>,
        roleplay: Map<Long, RoleplaySettingsSnapshot>?
    ) {
        dataStore.edit { prefs ->
            val current: MutableMap<String, JsonElement> = decode(prefs[key]).toMutableMap()
            allIds.forEach { id ->
                val entry: MutableMap<String, JsonElement> =
                    (current[id.toString()] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
                entry["storyModeEnabled"] = JsonPrimitive(id in enabledIds)
                if (roleplay != null) {
                    val rp = roleplay[id] ?: RoleplaySettingsSnapshot()
                    entry["roleplayMode"] = JsonPrimitive(rp.roleplayMode)
                    entry["romanceRatio"] = JsonPrimitive(rp.romanceRatio)
                    entry["replyLength"] = JsonPrimitive(rp.replyLength)
                    entry["stateCard"] = JsonPrimitive(rp.stateCard)
                }
                current[id.toString()] = JsonObject(entry)
            }
            prefs[key] = JsonObject(current).toString()
        }
    }
}
