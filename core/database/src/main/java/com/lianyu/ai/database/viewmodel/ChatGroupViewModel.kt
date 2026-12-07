package com.lianyu.ai.database.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lianyu.ai.common.GroupMemberProfileStore
import com.lianyu.ai.database.AppDatabase
import com.lianyu.ai.database.model.ChatGroup
import com.lianyu.ai.database.model.toGroupMemberProfile
import com.lianyu.ai.database.repository.CompanionRepository
import com.lianyu.ai.database.repository.ChatGroupRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

class ChatGroupViewModel(application: Application) : AndroidViewModel(application) {
    private val repository: ChatGroupRepository
    private val companionRepository: CompanionRepository
    private val memberProfileStore = GroupMemberProfileStore(application)
    val groups: Flow<List<ChatGroup>>

    init {
        val database = AppDatabase.getDatabase(application)
        repository = ChatGroupRepository(database.chatGroupDao())
        companionRepository = CompanionRepository(database.companionDao())
        groups = repository.getAllGroups()
    }

    fun createGroup(name: String, companionIds: List<Long>) {
        viewModelScope.launch {
            val group = ChatGroup(
                name = name,
                companionIds = companionIds.joinToString(",")
            )
            val groupId = repository.insertGroup(group)
            // 加入群时把每个成员在单聊里的设定复制一份存到这个群里，之后和单聊互不影响
            companionIds.forEach { companionId ->
                companionRepository.getCompanionById(companionId)?.let { companion ->
                    memberProfileStore.save(groupId, companionId, companion.toGroupMemberProfile())
                }
            }
        }
    }

    fun deleteGroup(group: ChatGroup) {
        viewModelScope.launch {
            repository.deleteGroup(group)
            memberProfileStore.removeGroup(group.id)
        }
    }

    fun updateGroup(group: ChatGroup) {
        viewModelScope.launch {
            repository.updateGroup(group)
        }
    }
}
