package com.avathon.routebook

import app.cash.turbine.test
import com.avathon.routebook.data.repo.StopRepository
import com.avathon.routebook.ui.list.StopsListViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
}
