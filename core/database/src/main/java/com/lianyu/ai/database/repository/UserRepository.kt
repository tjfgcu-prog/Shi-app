package com.lianyu.ai.database.repository

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.lianyu.ai.common.UserSelfProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.lianyu.ai.database.model.BannerTransform

class UserRepository(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("user_prefs", Context.MODE_PRIVATE)

    private val _userName = MutableStateFlow(prefs.getString("user_name", "我") ?: "我")
    val userName: StateFlow<String> = _userName

    private val _userAvatar = MutableStateFlow(prefs.getString("user_avatar", null))
    val userAvatar: StateFlow<String?> = _userAvatar

    private val _userBanner = MutableStateFlow(prefs.getString("user_banner", null))
    val userBanner: StateFlow<String?> = _userBanner

    private val _bannerTransform = MutableStateFlow(
        BannerTransform(
            scale = prefs.getFloat("banner_scale", 1f),
            offsetX = prefs.getFloat("banner_offset_x", 0f),
            offsetY = prefs.getFloat("banner_offset_y", 0f)
        ).sanitized()
    )
    val bannerTransform: StateFlow<BannerTransform> = _bannerTransform

    fun updateUserName(name: String) {
        prefs.edit { putString("user_name", name) }
        _userName.value = name
    }

    fun updateUserAvatar(avatarUri: String?) {
        if (avatarUri != null) {
            prefs.edit { putString("user_avatar", avatarUri) }
        } else {
            prefs.edit { remove("user_avatar") }
        }
        _userAvatar.value = avatarUri
    }

    fun updateUserBanner(bannerUri: String?) {
        if (bannerUri != null) {
            prefs.edit { putString("user_banner", bannerUri) }
        } else {
            prefs.edit { remove("user_banner") }
        }
        _userBanner.value = bannerUri
    }

    fun updateBannerTransform(transform: BannerTransform) {
        val t = transform.sanitized()
        prefs.edit {
            putFloat("banner_scale", t.scale)
            putFloat("banner_offset_x", t.offsetX)
            putFloat("banner_offset_y", t.offsetY)
        }
        _bannerTransform.value = t
        }
    
    
    // ── 我的信息 ──
    // 直接读写 SharedPreferences，不缓存：项目里有多个 UserRepository 实例，缓存会互相读到旧值。

    init {
        migrateOldSelfProfile()
    }

    /**
     * 一次性迁移：原来单独存的"职业/身份""希望被称呼为"并入补充说明，
     * 旧版"这个角色眼中的我"里除补充说明外的项（姓名、性别、年龄等）不再使用，一并清掉。
     */
    private fun migrateOldSelfProfile() {
        if (prefs.getBoolean("self_profile_v2", false)) return
        val occupation = prefs.getString("self_occupation", "").orEmpty().trim()
        val callName = prefs.getString("self_call_name", "").orEmpty().trim()
        val oldNote = prefs.getString("self_note", "").orEmpty().trim()
        val merged = buildList {
            if (oldNote.isNotEmpty()) add(oldNote)
            if (occupation.isNotEmpty()) add("职业/身份：$occupation")
            if (callName.isNotEmpty()) add("希望被称呼为：$callName")
        }.joinToString("\n").take(UserSelfProfile.NOTE_MAX)
        prefs.edit {
            if (merged.isEmpty()) remove("self_note") else putString("self_note", merged)
            remove("self_occupation")
            remove("self_call_name")
            // 旧版每个角色专属的姓名/性别/年龄/职业/称呼
            prefs.all.keys
                .filter { it.startsWith("self_c") && listOf("_name", "_gender", "_age", "_occupation", "_call_name").any { suffix -> it.endsWith(suffix) } }
                .forEach { remove(it) }
            putBoolean("self_profile_v2", true)
        }
    }

    /** "我的信息"。姓名就是聊天昵称（user_name）；默认值"我"视为未填。 */
    fun getSelfProfile(): UserSelfProfile = UserSelfProfile(
        name = (prefs.getString("user_name", "") ?: "").takeIf { it != "我" } ?: "",
        gender = prefs.getString("self_gender", "") ?: "",
        age = prefs.getString("self_age", "") ?: "",
        body = prefs.getString("self_body", "") ?: "",
        note = prefs.getString("self_note", "") ?: ""
    )

    /** 保存"我的信息"。姓名非空时同步改聊天昵称；姓名留空则不动昵称。 */
    fun updateSelfProfile(profile: UserSelfProfile) {
        if (profile.name.isNotBlank()) updateUserName(profile.name.trim())
        prefs.edit {
            putOrRemove("self_gender", profile.gender)
            putOrRemove("self_age", profile.age)
            putOrRemove("self_body", profile.body.take(UserSelfProfile.BODY_MAX))
            putOrRemove("self_note", profile.note.take(UserSelfProfile.NOTE_MAX))
        }
    }

    // ── 这个角色眼中的我 ──
    // 每个角色一个开关和一份自己的补充说明。开：该角色用自己的补充说明，完全替代全局的；
    // 关：用全局的。名字、性别、年龄、体型永远用全局，不受影响。

    fun isCompanionSelfViewEnabled(companionId: Long): Boolean =
        prefs.getBoolean("self_c${companionId}_enabled", false)

    fun setCompanionSelfViewEnabled(companionId: Long, enabled: Boolean) {
        prefs.edit { putBoolean("self_c${companionId}_enabled", enabled) }
    }

    fun getCompanionSelfNote(companionId: Long): String =
        prefs.getString("self_c${companionId}_note", "") ?: ""

    fun setCompanionSelfNote(companionId: Long, note: String) {
        prefs.edit { putOrRemove("self_c${companionId}_note", note.take(UserSelfProfile.NOTE_MAX)) }
    }

    /** 删除角色时调用。 */
    fun clearCompanionSelfProfile(companionId: Long) {
        prefs.edit {
            remove("self_c${companionId}_enabled")
            remove("self_c${companionId}_note")
        }
    }

    /**
     * 提示词实际使用的版本：
     * companionId 为 null（群聊）只用全局"我的信息"；
     * 单聊在该角色开了"这个角色眼中的我"时，补充说明换成该角色自己的，其余项仍用全局。
     */
    fun getEffectiveSelfProfile(companionId: Long?): UserSelfProfile {
        val base = getSelfProfile()
        if (companionId == null || !isCompanionSelfViewEnabled(companionId)) return base
        return base.copy(note = getCompanionSelfNote(companionId))
    }

    private fun SharedPreferences.Editor.putOrRemove(key: String, value: String) {
        val v = value.trim()
        if (v.isEmpty()) remove(key) else putString(key, v)
    }
}
