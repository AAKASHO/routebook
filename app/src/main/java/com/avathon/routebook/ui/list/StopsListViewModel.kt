package com.avathon.routebook.ui.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.avathon.routebook.di.AppContainer
import com.avathon.routebook.domain.Stop
import com.avathon.routebook.data.repo.StopRepository
import kotlinx.coroutines.delay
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
    /** The last refresh attempt failed (flaky server, or no network). Cleared by the next success. */
    val refreshFailed: Boolean = false,
) {
    // Offline with nothing stored yet -> show a Retry empty state, never an endless spinner.
    //
    // Only claim "no stops" when we know why: the fetch failed, or we are offline. A successful
    // fetch clears isRefreshing a moment BEFORE Room re-emits the new rows, so "empty and not
    // refreshing" alone would flash this screen on every first launch.
    val showEmptyState: Boolean
        get() = loadedFromDb && stops.isEmpty() && !isRefreshing && (refreshFailed || !isOnline)

    // First launch: nothing stored and the first fetch is in flight. Say so instead of showing a blank list.
    val showInitialLoading: Boolean get() = stops.isEmpty() && isRefreshing
}

class StopsListViewModel(
    private val repository: StopRepository,
    online: Flow<Boolean>,
) : ViewModel() {

    private val isRefreshing = MutableStateFlow(false)
    private val loadedFromDb = MutableStateFlow(false)
    private val refreshFailed = MutableStateFlow(false)

    val uiState: StateFlow<ListUiState> = combine(
        repository.observeStops(),
        online,
        repository.lastSynced,
        isRefreshing,
        loadedFromDb,
        refreshFailed,
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val stops = values[0] as List<Stop>
        val online = values[1] as Boolean
        val lastSynced = values[2] as Long?
        val refreshing = values[3] as Boolean
        val loaded = values[4] as Boolean
        val failed = values[5] as Boolean
        ListUiState(
            stops = stops,
            isOnline = online,
            lastSyncedAt = lastSynced,
            isRefreshing = refreshing,
            loadedFromDb = loaded,
            refreshFailed = failed,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ListUiState())

    init {
        viewModelScope.launch { loadedFromDb.value = true }
        refresh()
        // Coming back online should fetch by itself: a courier who opened the app in a dead zone
        // must not have to know to pull-to-refresh once signal returns.
        viewModelScope.launch {
            var wasOnline: Boolean? = null
            online.collect { now ->
                if (wasOnline == false && now) refresh()
                wasOnline = now
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            if (isRefreshing.value) return@launch // a fetch is already in flight
            isRefreshing.value = true
            var failed = repository.refresh().isFailure
            // Nothing stored yet and the fetch failed (the server is flaky by design): try again a
            // couple of times before showing the courier an error screen.
            var retries = 0
            while (failed && retries < FIRST_LOAD_RETRIES && repository.hasStops().not()) {
                delay(RETRY_DELAY_MS)
                failed = repository.refresh().isFailure
                retries++
            }
            refreshFailed.value = failed
            isRefreshing.value = false
        }
    }

    companion object {
        private const val FIRST_LOAD_RETRIES = 2
        private const val RETRY_DELAY_MS = 1_000L

        fun factory(container: AppContainer) = viewModelFactory {
            initializer { StopsListViewModel(container.repository, container.connectivity.online) }
        }
    }
}
