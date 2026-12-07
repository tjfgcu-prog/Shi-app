package com.lianyu.ai.feature.profile

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.lianyu.ai.common.UserSelfProfile
import com.lianyu.ai.database.repository.UserRepository
import com.lianyu.ai.domain.ServiceRegistry
import kotlinx.coroutines.flow.StateFlow

class MyInfoViewModel(application: Application) : AndroidViewModel(application) {
    // 用 ServiceRegistry 里的同一个 UserRepository，姓名/头像的 StateFlow 才会和「我」页同步
    private val userRepository by lazy { ServiceRegistry.getOrThrow(UserRepository::class.java) }

    val userName: StateFlow<String> by lazy { userRepository.userName }
    val userAvatar: StateFlow<String?> by lazy { userRepository.userAvatar }

    fun getSelf(): UserSelfProfile = userRepository.getSelfProfile()

    /** 只改性别、年龄、体型、补充说明；姓名在「我」页改。 */
    fun save(gender: String, age: String, body: String, note: String) {
        userRepository.updateSelfProfile(
            userRepository.getSelfProfile().copy(gender = gender, age = age, body = body, note = note)
        )
    }
}
