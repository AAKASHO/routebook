package com.avathon.routebook.ui.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.avathon.routebook.di.AppContainer
import com.avathon.routebook.domain.Stop
import com.avathon.routebook.data.repo.StopRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ListUiState(
    val stops: List<Stop> = emptyList(),
    val isOnline: Boolean = true,
    val lastSyncedAt: Long? = null,
    val isRefreshing: Boolean = false,
    val loadedFromDb: Boolean = false,
) {
    // Offline with nothing stored yet -> show a Retry empty state, never an endless spinner.
    val showEmptyState: Boolean get() = loadedFromDb && stops.isEmpty() && !isRefreshing
}

class StopsListViewModel(
    private val repository: StopRepository,
    online: Flow<Boolean>,
) : ViewModel() {

    private val isRefreshing = MutableStateFlow(false)
    private val loadedFromDb = MutableStateFlow(false)

    val uiState: StateFlow<ListUiState> = combine(
        repository.observeStops(),
        online,
        repository.lastSynced,
        isRefreshing,
        loadedFromDb,
    ) { stops, online, lastSynced, refreshing, loaded ->
        ListUiState(
            stops = stops,
            isOnline = online,
            lastSyncedAt = lastSynced,
            isRefreshing = refreshing,
            loadedFromDb = loaded,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ListUiState())

    init {
        viewModelScope.launch { loadedFromDb.value = true }
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            isRefreshing.value = true
            repository.refresh()
            isRefreshing.value = false
        }
    }

    companion object {
        fun factory(container: AppContainer) = viewModelFactory {
            initializer { StopsListViewModel(container.repository, container.connectivity.online) }
        }
    }
}
