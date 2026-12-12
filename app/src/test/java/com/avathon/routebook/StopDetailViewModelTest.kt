package com.avathon.routebook

import androidx.lifecycle.SavedStateHandle
import com.avathon.routebook.data.repo.StopRepository
import com.avathon.routebook.domain.FailureReason
import com.avathon.routebook.domain.StopStatus
import com.avathon.routebook.domain.SyncState
import com.avathon.routebook.ui.detail.StopDetailViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Covers the Stop detail rules from the brief: the required recipient name on Mark delivered, the
 * fixed failure reasons with a note required only for "Other", and in-progress input surviving
 * process death via [SavedStateHandle].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StopDetailViewModelTest {

    @Before fun setUp() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private val stopId = "stp_1"

    /** A dao pre-seeded with one editable (synced, pending-status) stop. */
    private fun daoWithStop() = FakeStopDao().also {
        it.seed(stopEntity(stopId, 1, status = StopStatus.PENDING, syncState = SyncState.SYNCED))
    }

    private fun repoWith(dao: FakeStopDao) = StopRepository(
        dao = dao,
        api = TestRouteApi(),
        scheduler = RecordingSyncScheduler(),
        lastSyncStore = FakeLastSyncStore(),
    )

    private fun vmWith(
        dao: FakeStopDao,
        handle: SavedStateHandle = SavedStateHandle(),
    ) = StopDetailViewModel(handle, repoWith(dao), stopId)

    @Test
    fun mark_delivered_is_ignored_when_the_recipient_name_is_blank() = runTest {
        val dao = daoWithStop()
        val vm = vmWith(dao)
        vm.setRecipient("   ") // whitespace only

        var done = false
        vm.markDelivered { done = true }
        advanceUntilIdle()

        assertFalse("onDone must not fire when the name is blank", done)
        val stop = dao.getStop(stopId)!!
        assertEquals(StopStatus.PENDING, stop.status)
        assertEquals(SyncState.SYNCED, stop.syncState) // nothing was written
    }

    @Test
    fun mark_delivered_saves_pending_with_the_trimmed_recipient() = runTest {
        val dao = daoWithStop()
        val vm = vmWith(dao)
        vm.setRecipient("  Asha Verma  ")

        var done = false
        vm.markDelivered { done = true }
        advanceUntilIdle()

        assertTrue(done)
        val stop = dao.getStop(stopId)!!
        assertEquals(StopStatus.DELIVERED, stop.status)
        assertEquals("Asha Verma", stop.recipientName)
        assertEquals(SyncState.PENDING, stop.syncState)
    }

    @Test
    fun mark_failed_with_other_is_ignored_without_a_note() = runTest {
        val dao = daoWithStop()
        val vm = vmWith(dao)
        vm.setReason(FailureReason.OTHER) // no note

        var done = false
        vm.markFailed { done = true }
        advanceUntilIdle()

        assertFalse("Other requires a note", done)
        assertEquals(StopStatus.PENDING, dao.getStop(stopId)!!.status)
    }

    @Test
    fun mark_failed_with_other_saves_when_a_note_is_given() = runTest {
        val dao = daoWithStop()
        val vm = vmWith(dao)
        vm.setReason(FailureReason.OTHER)
        vm.setNote("Gate locked, guard not available")

        var done = false
        vm.markFailed { done = true }
        advanceUntilIdle()

        assertTrue(done)
        val stop = dao.getStop(stopId)!!
        assertEquals(StopStatus.FAILED, stop.status)
        assertEquals(FailureReason.OTHER, stop.failureReason)
        assertEquals("Gate locked, guard not available", stop.failureNote)
    }

    @Test
    fun mark_failed_with_a_fixed_reason_needs_no_note() = runTest {
        val dao = daoWithStop()
        val vm = vmWith(dao)
        vm.setReason(FailureReason.NOBODY_HOME)

        var done = false
        vm.markFailed { done = true }
        advanceUntilIdle()

        assertTrue(done)
        val stop = dao.getStop(stopId)!!
        assertEquals(StopStatus.FAILED, stop.status)
        assertEquals(FailureReason.NOBODY_HOME, stop.failureReason)
        assertNull(stop.failureNote)
    }

    @Test
    fun mark_delivered_does_not_navigate_back_when_the_stop_went_read_only() = runTest {
        // The stop synced (became read-only) while the dialog was open: the repository rejects the
        // write. The VM must NOT fire onDone — navigating back here looked like a save but discarded
        // the courier's action — and must surface why instead.
        val dao = FakeStopDao().also {
            it.seed(stopEntity(stopId, 1, status = StopStatus.DELIVERED, syncState = SyncState.SYNCED, recipientName = "Priya"))
        }
        val vm = vmWith(dao)
        vm.setRecipient("Asha Verma")

        var done = false
        vm.markDelivered { done = true }
        advanceUntilIdle()

        assertFalse("read-only write must not navigate back", done)
        assertEquals(StopDetailViewModel.READ_ONLY_MESSAGE, vm.message.value)
        // the synced row is untouched
        assertEquals("Priya", dao.getStop(stopId)!!.recipientName)
    }

    @Test
    fun in_progress_recipient_survives_process_death() = runTest {
        val dao = daoWithStop()
        val handle = SavedStateHandle()
        vmWith(dao, handle).setRecipient("Half-typed name")

        // A new ViewModel built from the same SavedStateHandle stands in for the recreated process.
        val recreated = vmWith(dao, handle)
        assertEquals("Half-typed name", recreated.recipientInput.value)
    }
}
