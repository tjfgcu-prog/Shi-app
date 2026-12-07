package com.lianyu.ai.feature.profile

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lianyu.ai.database.model.CompanionEntity
import com.lianyu.ai.database.repository.CompanionRepository
import com.lianyu.ai.domain.ServiceRegistry
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

class RoleplayCompanionListViewModel(application: Application) : AndroidViewModel(application) {
    private val companionRepository by lazy { ServiceRegistry.getOrThrow(CompanionRepository::class.java) }

    val companions: StateFlow<List<CompanionEntity>> by lazy {
        companionRepository.getAllCompanions()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    }
}
