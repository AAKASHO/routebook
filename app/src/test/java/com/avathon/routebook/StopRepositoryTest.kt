package com.avathon.routebook

import com.avathon.routebook.data.repo.StopRepository
import com.avathon.routebook.domain.FailureReason
import com.avathon.routebook.domain.StopStatus
import com.avathon.routebook.domain.SyncState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StopRepositoryTest {

    private fun repo(
        dao: FakeStopDao,
        api: TestRouteApi,
        scheduler: RecordingSyncScheduler = RecordingSyncScheduler(),
    ) = StopRepository(
        dao = dao,
        api = api,
        scheduler = scheduler,
        lastSyncStore = FakeLastSyncStore(),
        now = { 100L },
        newRequestId = { "req-fixed" },
    )

    // --- Criterion 7: refresh must NOT overwrite an un-synced local change ---
    @Test
    fun refresh_keeps_unsynced_local_change() = runTest {
        val dao = FakeStopDao()
        // Local: courier marked it DELIVERED, not yet synced.
        dao.insertIfAbsent(
            stopEntity(
                "stp_1", 1,
                status = StopStatus.DELIVERED,
                syncState = SyncState.PENDING,
                pendingRequestId = "req-1",
                recipientName = "Meera",
            )
        )
        // Server still says PENDING.
        val api = TestRouteApi(listOf(stopDto("stp_1", 1, status = "PENDING")))

        repo(dao, api).refresh()

        val after = dao.getStop("stp_1")!!
        assertEquals(StopStatus.DELIVERED, after.status)      // local value preserved
        assertEquals(SyncState.PENDING, after.syncState)
        assertEquals("Meera", after.recipientName)
    }

    @Test
    fun refresh_updates_synced_rows_from_server() = runTest {
        val dao = FakeStopDao()
        dao.insertIfAbsent(stopEntity("stp_2", 2, status = StopStatus.PENDING, syncState = SyncState.SYNCED))
        val api = TestRouteApi(listOf(stopDto("stp_2", 2, status = "DELIVERED")))

        repo(dao, api).refresh()

        val after = dao.getStop("stp_2")!!
        assertEquals(StopStatus.DELIVERED, after.status)
        assertEquals(SyncState.SYNCED, after.syncState)
    }

    @Test
    fun markDelivered_writes_pending_with_requestId_and_schedules_sync() = runTest {
        val dao = FakeStopDao()
        dao.insertIfAbsent(stopEntity("stp_1", 1, syncState = SyncState.SYNCED))
        val scheduler = RecordingSyncScheduler()

        repo(dao, TestRouteApi(), scheduler).markDelivered("stp_1", "Priya")

        val after = dao.getStop("stp_1")!!
        assertEquals(StopStatus.DELIVERED, after.status)
        assertEquals(SyncState.PENDING, after.syncState)
        assertEquals("Priya", after.recipientName)
        assertNotNull(after.pendingRequestId)
        assertEquals(1, scheduler.count)
    }

    @Test
    fun syncPending_pushes_and_marks_synced() = runTest {
        val dao = FakeStopDao()
        dao.insertIfAbsent(
            stopEntity(
                "stp_1", 1,
                status = StopStatus.FAILED,
                syncState = SyncState.PENDING,
                pendingRequestId = "req-9",
                failureReason = FailureReason.NOBODY_HOME,
            )
        )
        val api = TestRouteApi(listOf(stopDto("stp_1", 1)))

        val allSynced = repo(dao, api).syncPending()

        assertTrue(allSynced)
        val after = dao.getStop("stp_1")!!
        assertEquals(SyncState.SYNCED, after.syncState)
        assertNull(after.pendingRequestId)
        // Pushed exactly once, with the row's idempotency key.
        assertEquals(1, api.updates.size)
        assertEquals("req-9", api.updates.first().second.requestId)
    }

    @Test
    fun syncPending_keeps_pending_and_counts_attempt_on_failure() = runTest {
        val dao = FakeStopDao()
        dao.insertIfAbsent(
            stopEntity(
                "stp_1", 1,
                status = StopStatus.DELIVERED,
                syncState = SyncState.PENDING,
                pendingRequestId = "req-3",
            )
        )
        val api = TestRouteApi(listOf(stopDto("stp_1", 1))).apply { failUpdates = true }

        val allSynced = repo(dao, api).syncPending()

        assertTrue(!allSynced)
        val after = dao.getStop("stp_1")!!
        assertEquals(SyncState.PENDING, after.syncState)
        assertEquals(1, after.syncAttempts)
    }
}
