package com.avathon.routebook

import com.avathon.routebook.data.repo.StopRepository
import com.avathon.routebook.data.repo.toDomain
import com.avathon.routebook.domain.FailureReason
import com.avathon.routebook.domain.StopStatus
import com.avathon.routebook.domain.SyncState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/**
 * Regression tests for the concurrency / robustness rules of the sync engine. Each test names the
 * failure it guards against; most reproduce a race by running a "courier edit" or a "refresh" at
 * the exact moment the old implementation was vulnerable.
 */
class StopRepositorySyncTest {

    private class Setup(
        val dao: FakeStopDao = FakeStopDao(),
        val api: TestRouteApi = TestRouteApi(),
        val scheduler: RecordingSyncScheduler = RecordingSyncScheduler(),
    ) {
        private var ids = 0
        // Distinct id per edit, like production's UUID — a fixed id would hide reuse bugs.
        val repo = StopRepository(
            dao = dao, api = api, scheduler = scheduler, lastSyncStore = FakeLastSyncStore(),
            now = { 100L }, newRequestId = { "req-${++ids}" },
        )

        suspend fun givenServerAndLocalStop(id: String, sequence: Int) {
            api.serverStops[id] = stopDto(id, sequence)
            dao.insertIfAbsent(stopEntity(id, sequence))
        }
    }

    // ---- Item 5: an edit made while a push is in flight must not be overwritten -----------

    @Test
    fun edit_during_in_flight_push_is_not_overwritten_and_is_pushed_next() = runTest {
        val t = Setup()
        t.givenServerAndLocalStop("stp_1", 1)
        t.repo.markDelivered("stp_1", "Priya")

        var edited = false
        t.api.duringUpdate = {
            if (!edited) { edited = true; t.repo.markDelivered("stp_1", "Rahul") } // courier changes their mind mid-push
        }

        assertTrue(t.repo.syncPending())

        val row = t.dao.getStop("stp_1")!!
        assertEquals("the newer edit survives", "Rahul", row.recipientName)
        assertEquals(SyncState.SYNCED, row.syncState)
        assertEquals("both edits were pushed, in order", listOf("Priya", "Rahul"), t.api.updates.map { it.second.recipientName })
        assertEquals("server ends on the newest edit", "Rahul", t.api.serverStops["stp_1"]!!.recipientName)
    }

    @Test
    fun superseded_push_result_is_ignored_and_newer_edit_stays_pending() = runTest {
        val t = Setup()
        t.givenServerAndLocalStop("stp_1", 1)
        t.repo.markDelivered("stp_1", "Priya")

        var edited = false
        t.api.duringUpdate = {
            if (!edited) {
                edited = true
                t.repo.markDelivered("stp_1", "Rahul")
                t.api.failUpdates = true // stop the follow-up push so we can inspect the in-between state
            }
        }

        assertFalse(t.repo.syncPending())

        val row = t.dao.getStop("stp_1")!!
        assertEquals("Rahul", row.recipientName)             // not rolled back to Priya
        assertEquals(SyncState.PENDING, row.syncState)       // not falsely marked synced
        assertEquals("req-2", row.pendingRequestId)          // carries the NEWER edit's key
        assertEquals(1, row.syncAttempts)
    }

    // ---- Item 6: request-id reuse ---------------------------------------------------------

    @Test
    fun every_edit_gets_a_fresh_request_id() = runTest {
        val t = Setup()
        t.givenServerAndLocalStop("stp_1", 1)

        t.repo.markDelivered("stp_1", "Priya")
        val first = t.dao.getStop("stp_1")!!.pendingRequestId
        t.repo.markDelivered("stp_1", "Rahul")
        val second = t.dao.getStop("stp_1")!!.pendingRequestId

        assertNotNull(first)
        assertNotEquals(first, second)
    }

    @Test
    fun retrying_the_same_edit_reuses_its_request_id() = runTest {
        val t = Setup()
        t.givenServerAndLocalStop("stp_1", 1)
        t.repo.markDelivered("stp_1", "Priya")

        t.api.failUpdates = true
        assertFalse(t.repo.syncPending())
        assertFalse(t.repo.syncPending())
        t.api.failUpdates = false
        assertTrue(t.repo.syncPending())

        assertEquals("three attempts, one idempotency key", 1, t.api.attemptedRequestIds.toSet().size)
        assertEquals("applied exactly once", 1, t.api.updates.size)
    }

    @Test
    fun edit_after_a_lost_response_still_reaches_the_server() = runTest {
        // The server APPLIED the first push but the response was lost, so the app still thinks it
        // is pending. The courier then edits again. Reusing the first key would make the server
        // answer "already applied" and silently drop the second edit while we mark it synced.
        val t = Setup()
        t.givenServerAndLocalStop("stp_1", 1)
        t.repo.markDelivered("stp_1", "Priya")

        t.api.duringUpdate = { throw IOException("response lost") }
        assertFalse(t.repo.syncPending())
        assertEquals("Priya", t.api.serverStops["stp_1"]!!.recipientName) // server did apply it

        t.api.duringUpdate = null
        t.repo.markDelivered("stp_1", "Rahul")
        assertTrue(t.repo.syncPending())

        assertEquals("Rahul", t.api.serverStops["stp_1"]!!.recipientName)
        assertEquals("Rahul", t.dao.getStop("stp_1")!!.recipientName)
    }

    // ---- Item 7: refresh must never clobber a local change, even in a tiny race window ----

    @Test
    fun refresh_does_not_clobber_a_change_made_just_before_the_server_write() = runTest {
        val dao = FakeStopDao()
        val interleaving = InterleavingDao(dao)
        val api = TestRouteApi()
        val repo = StopRepository(interleaving, api, RecordingSyncScheduler(), FakeLastSyncStore())
        dao.insertIfAbsent(stopEntity("stp_1", 1))
        api.serverStops["stp_1"] = stopDto("stp_1", 1, status = "PENDING")

        var fired = false
        interleaving.beforeServerWrite = {
            if (!fired) { fired = true; repo.markDelivered("stp_1", "Meera") } // courier acts in the gap
        }

        repo.refresh().getOrThrow()

        val row = dao.getStop("stp_1")!!
        assertEquals(StopStatus.DELIVERED, row.status)
        assertEquals("Meera", row.recipientName)
        assertEquals(SyncState.PENDING, row.syncState)
    }

    @Test
    fun refresh_does_not_clobber_a_change_made_during_the_network_fetch() = runTest {
        val t = Setup()
        t.givenServerAndLocalStop("stp_1", 1)
        t.api.duringFetch = { t.repo.markDelivered("stp_1", "Meera") } // fetch returns the stale PENDING snapshot

        t.repo.refresh().getOrThrow()

        val row = t.dao.getStop("stp_1")!!
        assertEquals(StopStatus.DELIVERED, row.status)
        assertEquals(SyncState.PENDING, row.syncState)
    }

    @Test
    fun a_stale_snapshot_cannot_undo_a_change_that_was_edited_AND_synced_during_the_fetch() = runTest {
        // Slow refresh: it fetched "PENDING", then the courier marked Delivered and that change was
        // pushed and acknowledged (row is SYNCED again) before the refresh got to write. The
        // snapshot is older than the row, so it must be discarded.
        val t = Setup()
        t.givenServerAndLocalStop("stp_1", 1)
        t.api.duringFetch = {
            t.repo.markDelivered("stp_1", "Meera")
            t.repo.syncPending()
        }

        t.repo.refresh().getOrThrow()

        val row = t.dao.getStop("stp_1")!!
        assertEquals(StopStatus.DELIVERED, row.status)
        assertEquals("Meera", row.recipientName)
    }

    @Test
    fun refresh_adds_new_stops_and_updates_synced_ones_in_the_same_pass() = runTest {
        val t = Setup()
        t.dao.insertIfAbsent(stopEntity("stp_1", 1, status = StopStatus.PENDING))
        t.dao.insertIfAbsent(stopEntity("stp_2", 2, status = StopStatus.PENDING))
        t.repo.markDelivered("stp_2", "Meera") // stp_2 is pending locally
        t.api.serverStops["stp_1"] = stopDto("stp_1", 1, status = "DELIVERED")
        t.api.serverStops["stp_2"] = stopDto("stp_2", 2, status = "PENDING")
        t.api.serverStops["stp_3"] = stopDto("stp_3", 3)

        t.repo.refresh().getOrThrow()

        assertEquals(StopStatus.DELIVERED, t.dao.getStop("stp_1")!!.status)   // synced row updated
        assertEquals(SyncState.PENDING, t.dao.getStop("stp_2")!!.syncState)   // pending row kept
        assertNotNull(t.dao.getStop("stp_3"))                                  // new row inserted
    }

    // ---- Local edit rules ------------------------------------------------------------------

    @Test
    fun a_synced_closed_stop_is_read_only_at_the_data_layer() = runTest {
        val t = Setup()
        t.dao.insertIfAbsent(stopEntity("stp_1", 1, status = StopStatus.DELIVERED, recipientName = "Priya"))

        assertFalse(t.repo.markFailed("stp_1", FailureReason.NOBODY_HOME, null))

        val row = t.dao.getStop("stp_1")!!
        assertEquals(StopStatus.DELIVERED, row.status)
        assertEquals(0, t.scheduler.count) // nothing to sync
    }

    @Test
    fun an_unsynced_closed_stop_can_still_be_changed() = runTest {
        val t = Setup()
        t.givenServerAndLocalStop("stp_1", 1)
        t.repo.markDelivered("stp_1", "Priya")

        assertTrue(t.repo.markFailed("stp_1", FailureReason.REFUSED, null))

        val row = t.dao.getStop("stp_1")!!
        assertEquals(StopStatus.FAILED, row.status)
        assertEquals(FailureReason.REFUSED, row.failureReason)
        assertNull(row.recipientName)
    }

    @Test
    fun marking_failed_records_the_failure_note_without_touching_the_delivery_note() = runTest {
        val t = Setup()
        t.dao.insertIfAbsent(stopEntity("stp_1", 1, note = "Leave with security"))

        // A fixed reason with no note: delivery instruction kept, no failure note.
        t.repo.markFailed("stp_1", FailureReason.NOBODY_HOME, note = null)
        t.dao.getStop("stp_1")!!.let {
            assertEquals("Leave with security", it.note)
            assertNull(it.failureNote)
        }

        // OTHER with a note: the note lands in failureNote, the delivery instruction is still intact.
        t.repo.markFailed("stp_1", FailureReason.OTHER, note = "Gate locked, guard away")
        t.dao.getStop("stp_1")!!.let {
            assertEquals("Leave with security", it.note)
            assertEquals("Gate locked, guard away", it.failureNote)
        }
    }

    // ---- Item 4: a change made while the worker is running must not be left behind --------

    @Test
    fun a_change_made_while_a_sync_pass_is_running_is_pushed_by_that_same_run() = runTest {
        val t = Setup()
        t.givenServerAndLocalStop("stp_1", 1)
        t.givenServerAndLocalStop("stp_2", 2)
        t.repo.markDelivered("stp_1", "Priya")

        var marked = false
        t.api.duringUpdate = {
            if (!marked) { marked = true; t.repo.markDelivered("stp_2", "Rahul") } // lands after the worker read its list
        }

        assertTrue(t.repo.syncPending())

        assertTrue("nothing left behind", t.dao.getPending().isEmpty())
        assertEquals(setOf("stp_1", "stp_2"), t.api.updates.map { it.first }.toSet())
    }

    @Test
    fun resumePendingSync_requests_a_sync_only_when_something_is_pending() = runTest {
        val t = Setup()
        t.givenServerAndLocalStop("stp_1", 1)

        t.repo.resumePendingSync()
        assertEquals("nothing pending -> no work queued", 0, t.scheduler.count)

        t.repo.markDelivered("stp_1", "Priya")
        val afterMark = t.scheduler.count
        t.repo.resumePendingSync()
        assertEquals("pending row -> a sync is (re)queued", afterMark + 1, t.scheduler.count)
    }

    @Test
    fun resumePendingSync_requests_a_refresh_only_when_nothing_is_stored() = runTest {
        val empty = Setup()
        empty.repo.resumePendingSync()
        assertEquals(1, empty.scheduler.refreshCount)

        val stored = Setup()
        stored.givenServerAndLocalStop("stp_1", 1)
        stored.repo.resumePendingSync()
        assertEquals(0, stored.scheduler.refreshCount)
    }

    @Test
    fun load_hands_a_failed_fetch_to_the_background_but_not_a_successful_one() = runTest {
        val t = Setup()
        t.api.failFetch = true
        assertEquals(true, t.repo.load().isFailure)
        assertEquals(1, t.scheduler.refreshCount)

        t.api.failFetch = false
        assertEquals(true, t.repo.load().isSuccess)
        assertEquals("success queues nothing", 1, t.scheduler.refreshCount)
    }

    // ---- Item 8: failures must be contained --------------------------------------------------

    @Test
    fun one_poisoned_row_does_not_block_other_rows_or_throw() = runTest {
        val t = Setup()
        t.givenServerAndLocalStop("stp_1", 1)
        t.givenServerAndLocalStop("stp_2", 2)
        t.repo.markDelivered("stp_1", "Priya")
        t.repo.markDelivered("stp_2", "Rahul")
        t.api.poisonIds += "stp_1" // fails with a NON-IO exception

        val allSynced = t.repo.syncPending() // must not throw

        assertFalse(allSynced)
        assertEquals(SyncState.SYNCED, t.dao.getStop("stp_2")!!.syncState) // healthy row still went out
        val poisoned = t.dao.getStop("stp_1")!!
        assertEquals(SyncState.PENDING, poisoned.syncState)                 // change not lost
        assertEquals(1, poisoned.syncAttempts)
    }

    @Test
    fun repeated_non_io_failures_surface_as_retrying_in_the_ui_model() = runTest {
        val t = Setup()
        t.givenServerAndLocalStop("stp_1", 1)
        t.repo.markDelivered("stp_1", "Priya")
        t.api.poisonIds += "stp_1"

        repeat(3) { t.repo.syncPending() }

        assertTrue(t.dao.getStop("stp_1")!!.toDomain().isRetrying)
    }

    @Test
    fun cancellation_is_propagated_not_swallowed() = runTest {
        val t = Setup()
        t.givenServerAndLocalStop("stp_1", 1)
        t.repo.markDelivered("stp_1", "Priya")
        t.api.duringUpdate = { throw CancellationException("worker stopped") }

        try {
            t.repo.syncPending()
            fail("CancellationException must propagate so WorkManager can stop the worker")
        } catch (expected: CancellationException) {
            // ok
        }
        // The change is still queued for the next run.
        assertEquals(SyncState.PENDING, t.dao.getStop("stp_1")!!.syncState)
    }
}
