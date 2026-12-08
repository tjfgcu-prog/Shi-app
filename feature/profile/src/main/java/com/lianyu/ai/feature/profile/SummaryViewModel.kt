package com.lianyu.ai.feature.profile

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lianyu.ai.database.model.CompanionEntity
import com.lianyu.ai.database.repository.CompanionRepository
import com.lianyu.ai.domain.ServiceRegistry
import com.lianyu.ai.domain.SummaryProvider
import com.lianyu.ai.domain.SummaryScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class SummaryViewModel(application: Application) : AndroidViewModel(application) {
    private val summaryProvider by lazy { ServiceRegistry.getOrThrow(SummaryProvider::class.java) }
    private val companionRepository by lazy { ServiceRegistry.getOrThrow(CompanionRepository::class.java) }

    val companions: Flow<List<CompanionEntity>> by lazy { companionRepository.getAllCompanions() }

    private val summaryRefresh = MutableStateFlow(0)

    fun getSummary(companionId: Long): Flow<String> =
        summaryRefresh.map { summaryProvider.getSummary(SummaryScope.COMPANION, companionId) }

    fun saveSummary(companionId: Long, summary: String) {
        viewModelScope.launch {
            summaryProvider.setSummary(SummaryScope.COMPANION, companionId, summary)
            summaryRefresh.value += 1
        }
    }

    fun clearSummary(companionId: Long) {
        viewModelScope.launch {
            summaryProvider.clear(SummaryScope.COMPANION, companionId)
            summaryRefresh.value += 1
        }
    }
}
