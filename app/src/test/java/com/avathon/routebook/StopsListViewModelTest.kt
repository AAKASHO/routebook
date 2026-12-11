package com.avathon.routebook

import app.cash.turbine.test
import com.avathon.routebook.data.repo.StopRepository
import com.avathon.routebook.ui.list.StopsListViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StopsListViewModelTest {

    @Before fun setUp() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test
    fun uiState_reflects_stored_stops_and_online_flag() = runTest {
        val dao = FakeStopDao()
        listOf(stopEntity("stp_1", 1), stopEntity("stp_2", 2)).forEach { dao.insertIfAbsent(it) }

        val repo = StopRepository(
            dao = dao,
            api = TestRouteApi(stops = emptyList()), // refresh() is a no-op; keeps seeded rows
            scheduler = RecordingSyncScheduler(),
            lastSyncStore = FakeLastSyncStore(),
        )
        val vm = StopsListViewModel(repo, online = flowOf(true))

        vm.uiState.test {
            var s = awaitItem()
            while (s.stops.isEmpty()) s = awaitItem()
            assertEquals(2, s.stops.size)
            assertTrue(s.isOnline)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun failed_first_fetch_is_reported_and_empty_state_is_shown() = runTest {
        val api = TestRouteApi().apply { failFetch = true }
        val vm = StopsListViewModel(repoWith(api), online = flowOf(true))

        vm.uiState.test {
            var s = awaitItem()
            while (!s.refreshFailed) s = awaitItem()
            assertTrue(s.showEmptyState)
            assertTrue(s.isOnline) // so the UI must NOT claim "you're offline"
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun regaining_connectivity_refreshes_without_user_action() = runTest {
        val api = TestRouteApi(stops = listOf(stopDto("stp_1", 1))).apply { failFetch = true }
        val online = MutableStateFlow(false)
        val vm = StopsListViewModel(repoWith(api), online = online)

        vm.uiState.test {
            var s = awaitItem()
            while (!s.refreshFailed) s = awaitItem() // first fetch failed while offline
            api.failFetch = false
            online.value = true                      // signal returns
            while (s.stops.isEmpty()) s = awaitItem()
            assertEquals(1, s.stops.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun one_flaky_first_fetch_recovers_by_itself() = runTest {
        val api = TestRouteApi(stops = listOf(stopDto("stp_1", 1)))
        var calls = 0
        api.duringFetch = { if (calls++ == 0) throw java.io.IOException("flaky") }
        val vm = StopsListViewModel(repoWith(api), online = flowOf(true))

        vm.uiState.test {
            var s = awaitItem()
            while (s.stops.isEmpty()) s = awaitItem()
            assertEquals(1, s.stops.size)
            assertEquals(false, s.refreshFailed) // the courier never saw an error
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun empty_state_never_shows_while_online_and_the_fetch_has_not_failed() {
        val justFinished = com.avathon.routebook.ui.list.ListUiState(
            stops = emptyList(), isOnline = true, loadedFromDb = true,
            isRefreshing = false, refreshFailed = false, // fetch done, Room not re-emitted yet
        )
        assertEquals(false, justFinished.showEmptyState)
        assertEquals(true, justFinished.copy(refreshFailed = true).showEmptyState)
        assertEquals(true, justFinished.copy(isOnline = false).showEmptyState)
    }

    private fun repoWith(api: TestRouteApi) = StopRepository(
        dao = FakeStopDao(), api = api,
        scheduler = RecordingSyncScheduler(), lastSyncStore = FakeLastSyncStore(),
    )
}
