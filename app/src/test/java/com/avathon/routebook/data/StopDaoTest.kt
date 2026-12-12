package com.avathon.routebook.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avathon.routebook.data.local.RouteBookDatabase
import com.avathon.routebook.data.local.StopDao
import com.avathon.routebook.domain.FailureReason
import com.avathon.routebook.domain.StopStatus
import com.avathon.routebook.domain.SyncState
import com.avathon.routebook.stopEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the REAL DAO SQL against a real (in-memory) Room/SQLite database. This is what proves the
 * guarded UPDATE statements actually enforce the invariants the repository relies on — the JVM
 * `FakeStopDao` merely mirrors them.
 */
@RunWith(AndroidJUnit4::class)
class StopDaoTest {

    private lateinit var db: RouteBookDatabase
    private lateinit var dao: StopDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(), RouteBookDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = db.stopDao()
    }

    @After
    fun tearDown() = db.close()

    private fun snapshot(
        id: String,
        status: StopStatus,
        expectedRevision: Int = 0,
        failureNote: String? = null,
    ) = suspend {
        dao.applyServerSnapshotIfSynced(
            id = id, sequence = 9, customerName = "Server Name", phone = "p", addressLine = "a",
            city = "c", postcode = "1", parcels = 3, note = "server note", status = status,
            recipientName = null, failureReason = null, failureNote = failureNote,
            serverUpdatedAt = "t-server", expectedRevision = expectedRevision,
        )
    }

    // ---- server -> DB ------------------------------------------------------------------

    @Test
    fun snapshot_older_than_the_row_is_discarded_even_after_the_row_synced_again() = runBlocking {
        dao.insertIfAbsent(stopEntity("stp_1", 1))
        // courier marks Delivered (revision 0 -> 1) and the push is acknowledged (SYNCED again)
        dao.recordLocalChange("stp_1", StopStatus.DELIVERED, "Priya", null, null, "req-1", 5L)
        dao.acknowledgePush("stp_1", 1, StopStatus.DELIVERED, "Priya", null, null, null, "t-ack")

        // a snapshot taken when the revision was still 0 arrives late
        val changed = snapshot("stp_1", StopStatus.PENDING, expectedRevision = 0)()

        assertEquals(0, changed)
        assertEquals(StopStatus.DELIVERED, dao.getStop("stp_1")!!.status)
    }

    @Test
    fun insertAllIfAbsent_inserts_new_rows_in_one_batch_and_reports_existing_ones() = runBlocking {
        dao.insertIfAbsent(stopEntity("stp_1", 1, status = StopStatus.DELIVERED, recipientName = "Priya"))

        val results = dao.insertAllIfAbsent(listOf(stopEntity("stp_1", 1), stopEntity("stp_2", 2), stopEntity("stp_3", 3)))

        assertEquals(listOf(true, false, false), results.map { it == -1L })
        assertEquals(3, dao.count())
        assertEquals("existing row untouched", StopStatus.DELIVERED, dao.getStop("stp_1")!!.status)
    }

    @Test
    fun insertIfAbsent_never_replaces_an_existing_row() = runBlocking {
        dao.insertIfAbsent(stopEntity("stp_1", 1, status = StopStatus.DELIVERED, recipientName = "Priya"))

        val result = dao.insertIfAbsent(stopEntity("stp_1", 1, status = StopStatus.PENDING))

        assertEquals(-1L, result)
        assertEquals(StopStatus.DELIVERED, dao.getStop("stp_1")!!.status)
    }

    @Test
    fun server_snapshot_is_applied_to_a_synced_row() = runBlocking {
        dao.insertIfAbsent(stopEntity("stp_1", 1))

        val changed = snapshot("stp_1", StopStatus.DELIVERED)()

        assertEquals(1, changed)
        val row = dao.getStop("stp_1")!!
        assertEquals(StopStatus.DELIVERED, row.status)
        assertEquals("Server Name", row.customerName)
        assertEquals("t-server", row.serverUpdatedAt)
    }

    @Test
    fun server_snapshot_carries_both_the_delivery_note_and_the_failure_note() = runBlocking {
        dao.insertIfAbsent(stopEntity("stp_1", 1))

        snapshot("stp_1", StopStatus.FAILED, failureNote = "Address did not exist")()

        val row = dao.getStop("stp_1")!!
        assertEquals("server note", row.note) // delivery instruction from the server
        assertEquals("Address did not exist", row.failureNote)
    }

    @Test
    fun server_snapshot_never_touches_a_pending_row() = runBlocking {
        dao.insertIfAbsent(stopEntity("stp_1", 1))
        dao.recordLocalChange("stp_1", StopStatus.DELIVERED, "Priya", null, null, "req-1", 5L)

        val changed = snapshot("stp_1", StopStatus.PENDING)()

        assertEquals("the WHERE clause rejects it", 0, changed)
        val row = dao.getStop("stp_1")!!
        assertEquals(StopStatus.DELIVERED, row.status)
        assertEquals("Priya", row.recipientName)
        assertEquals("Name 1", row.customerName) // nothing from the snapshot leaked in
    }

    // ---- courier -> DB -----------------------------------------------------------------

    @Test
    fun recordLocalChange_flags_pending_bumps_revision_and_stamps_the_new_key() = runBlocking {
        dao.insertIfAbsent(stopEntity("stp_1", 1))

        val first = dao.recordLocalChange("stp_1", StopStatus.DELIVERED, "Priya", null, null, "req-1", 5L)
        val afterFirst = dao.getStop("stp_1")!!
        val second = dao.recordLocalChange("stp_1", StopStatus.DELIVERED, "Rahul", null, null, "req-2", 6L)
        val afterSecond = dao.getStop("stp_1")!!

        assertEquals(1, first)
        assertEquals(1, second)
        assertEquals(SyncState.PENDING, afterFirst.syncState)
        assertEquals(1, afterFirst.localRevision)
        assertEquals("req-1", afterFirst.pendingRequestId)
        assertEquals(2, afterSecond.localRevision)
        assertEquals("a re-edit gets a fresh key", "req-2", afterSecond.pendingRequestId)
        assertEquals("Rahul", afterSecond.recipientName)
        assertEquals(0, afterSecond.syncAttempts)
    }

    @Test
    fun recordLocalChange_sets_the_failure_note_and_never_touches_the_delivery_note() = runBlocking {
        dao.insertIfAbsent(stopEntity("stp_1", 1, note = "Leave with security"))

        // A fixed reason carries no failure note; the delivery instruction must survive.
        dao.recordLocalChange("stp_1", StopStatus.FAILED, null, FailureReason.NOBODY_HOME, null, "r1", 1L)
        dao.getStop("stp_1")!!.let {
            assertEquals("Leave with security", it.note)
            assertNull(it.failureNote)
        }

        // OTHER carries a failure note — it lands in failureNote, NOT over the delivery instruction.
        dao.recordLocalChange("stp_1", StopStatus.FAILED, null, FailureReason.OTHER, "Gate locked", "r2", 2L)
        dao.getStop("stp_1")!!.let {
            assertEquals("Leave with security", it.note)
            assertEquals("Gate locked", it.failureNote)
        }
    }

    @Test
    fun a_synced_closed_stop_rejects_local_changes() = runBlocking {
        dao.insertIfAbsent(stopEntity("stp_1", 1, status = StopStatus.DELIVERED, recipientName = "Priya"))

        val changed = dao.recordLocalChange("stp_1", StopStatus.FAILED, null, FailureReason.REFUSED, null, "r1", 1L)

        assertEquals(0, changed)
        assertEquals(StopStatus.DELIVERED, dao.getStop("stp_1")!!.status)
    }

    @Test
    fun an_unknown_stop_rejects_local_changes() = runBlocking {
        assertEquals(0, dao.recordLocalChange("nope", StopStatus.DELIVERED, "x", null, null, "r1", 1L))
    }

    // ---- push results ------------------------------------------------------------------

    @Test
    fun acknowledgePush_marks_the_row_synced_when_the_revision_still_matches() = runBlocking {
        dao.insertIfAbsent(stopEntity("stp_1", 1))
        dao.recordLocalChange("stp_1", StopStatus.DELIVERED, "Priya", null, null, "req-1", 5L)
        val revision = dao.getStop("stp_1")!!.localRevision

        val changed = dao.acknowledgePush(
            "stp_1", revision, StopStatus.DELIVERED, "Priya", null, null, null, "t-ack"
        )

        assertEquals(1, changed)
        val row = dao.getStop("stp_1")!!
        assertEquals(SyncState.SYNCED, row.syncState)
        assertNull(row.pendingRequestId)
        assertNull(row.clientUpdatedAt)
        assertEquals("t-ack", row.serverUpdatedAt)
    }

    @Test
    fun acknowledgePush_is_ignored_when_the_row_was_edited_after_the_push_started() = runBlocking {
        dao.insertIfAbsent(stopEntity("stp_1", 1))
        dao.recordLocalChange("stp_1", StopStatus.DELIVERED, "Priya", null, null, "req-1", 5L)
        val pushedRevision = dao.getStop("stp_1")!!.localRevision
        dao.recordLocalChange("stp_1", StopStatus.DELIVERED, "Rahul", null, null, "req-2", 6L) // mid-push edit

        val changed = dao.acknowledgePush(
            "stp_1", pushedRevision, StopStatus.DELIVERED, "Priya", null, null, null, "t-ack"
        )

        assertEquals(0, changed)
        val row = dao.getStop("stp_1")!!
        assertEquals("Rahul", row.recipientName)
        assertEquals(SyncState.PENDING, row.syncState)
        assertEquals("req-2", row.pendingRequestId)
    }

    @Test
    fun recordPushFailure_only_bumps_the_counter_and_only_for_the_matching_revision() = runBlocking {
        dao.insertIfAbsent(stopEntity("stp_1", 1))
        dao.recordLocalChange("stp_1", StopStatus.DELIVERED, "Priya", null, null, "req-1", 5L)
        val revision = dao.getStop("stp_1")!!.localRevision

        assertEquals(1, dao.recordPushFailure("stp_1", revision))
        assertEquals(1, dao.recordPushFailure("stp_1", revision))
        assertEquals("stale revision is ignored", 0, dao.recordPushFailure("stp_1", revision - 1))

        val row = dao.getStop("stp_1")!!
        assertEquals(2, row.syncAttempts)
        assertEquals("Priya", row.recipientName) // data untouched
        assertEquals("req-1", row.pendingRequestId)
    }

    @Test
    fun getPending_returns_only_pending_rows_oldest_change_first() = runBlocking {
        dao.insertIfAbsent(stopEntity("stp_1", 1))
        dao.insertIfAbsent(stopEntity("stp_2", 2))
        dao.insertIfAbsent(stopEntity("stp_3", 3))
        dao.recordLocalChange("stp_3", StopStatus.DELIVERED, "A", null, null, "r3", 30L)
        dao.recordLocalChange("stp_1", StopStatus.DELIVERED, "B", null, null, "r1", 10L)

        assertEquals(listOf("stp_1", "stp_3"), dao.getPending().map { it.id })
    }
}
