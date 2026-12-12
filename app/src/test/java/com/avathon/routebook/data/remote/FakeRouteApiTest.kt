package com.avathon.routebook.data.remote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.random.Random

/**
 * Exercises the fake backend's own contract from the brief (independent of the repository): it seeds
 * 12 stops, throws when offline, treats requestId as an idempotency key, and persists its state to a
 * JSON file so it survives an app restart.
 *
 * The real app uses [Random.Default]; here a deterministic [Random] removes the 1-in-5 flakiness and
 * keeps the virtual-time delay short, so these tests assert behaviour, not luck.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FakeRouteApiTest {

    @get:Rule val tmp = TemporaryFolder()

    /** A path inside the temp folder that does NOT yet exist, matching a real first run in filesDir. */
    private fun freshFile() = File(tmp.root, "server.json")

    /** Never triggers the injected failure (nextInt(5) != 0) and keeps the delay at its floor. */
    private class NeverFailRandom : Random() {
        override fun nextBits(bitCount: Int): Int = 1
        override fun nextInt(until: Int): Int = 1
        override fun nextLong(from: Long, until: Long): Long = from
    }

    private fun api(file: File, online: Boolean = true, random: Random = NeverFailRandom()) =
        FakeRouteApi(file = file, isOnline = { online }, random = random)

    private fun update(
        status: String,
        requestId: String,
        recipient: String? = null,
        failureReason: String? = null,
        failureNote: String? = null,
    ) = StopUpdateDto(
        requestId = requestId,
        status = status,
        recipientName = recipient,
        failureReason = failureReason,
        failureNote = failureNote,
        clientUpdatedAt = "2026-12-11T10:00:00Z",
    )

    @Test
    fun first_run_seeds_twelve_stops_for_today() = runTest {
        val stops = api(freshFile()).getTodayStops()
        assertEquals(12, stops.size)
        assertEquals((1..12).toList(), stops.map { it.sequence })
    }

    @Test
    fun throws_when_the_device_is_offline() = runTest {
        val api = api(freshFile(), online = false)

        var fetchThrew = false
        try { api.getTodayStops() } catch (e: IOException) { fetchThrew = true }
        assertTrue("getTodayStops must throw IOException when offline", fetchThrew)

        var updateThrew = false
        try {
            api.updateStop("stp_1001", update("DELIVERED", "r1"))
        } catch (e: IOException) { updateThrew = true }
        assertTrue("updateStop must throw IOException when offline", updateThrew)
    }

    @Test
    fun update_changes_the_stored_status() = runTest {
        val api = api(freshFile())
        val before = api.getTodayStops().first { it.id == "stp_1001" }
        assertEquals("PENDING", before.status)

        val after = api.updateStop("stp_1001", update("DELIVERED", "r1", recipient = "Asha"))
        assertEquals("DELIVERED", after.status)
        assertEquals("Asha", after.recipientName)
        assertEquals("DELIVERED", api.getTodayStops().first { it.id == "stp_1001" }.status)
    }

    @Test
    fun the_same_requestId_is_applied_once_and_returns_the_stored_result() = runTest {
        val api = api(freshFile())
        val first = api.updateStop("stp_1001", update("DELIVERED", "same-id", recipient = "Asha"))

        // A second call with the SAME requestId but a DIFFERENT body must NOT re-apply; it returns
        // the stored result of the first apply.
        val second = api.updateStop("stp_1001", update("FAILED", "same-id"))

        assertEquals("DELIVERED", second.status)
        assertEquals("Asha", second.recipientName)
        assertEquals(first.updatedAt, second.updatedAt) // byte-for-byte the stored snapshot
        assertEquals("DELIVERED", api.getTodayStops().first { it.id == "stp_1001" }.status)
    }

    @Test
    fun a_failed_update_stores_the_failure_note_and_leaves_the_delivery_note_intact() = runTest {
        val api = api(freshFile())
        // stp_1001 is seeded with the delivery instruction "Call on arrival".
        assertEquals("Call on arrival", api.getTodayStops().first { it.id == "stp_1001" }.note)

        val after = api.updateStop(
            "stp_1001",
            update("FAILED", "r1", failureReason = "OTHER", failureNote = "Building gate locked"),
        )

        assertEquals("FAILED", after.status)
        assertEquals("Building gate locked", after.failureNote)
        assertEquals("the server's delivery note is never overwritten", "Call on arrival", after.note)
    }

    @Test
    fun state_survives_a_restart() = runTest {
        val file = freshFile()
        api(file).updateStop("stp_1001", update("DELIVERED", "r1", recipient = "Asha"))

        // A fresh instance over the same file stands in for an app restart: it reads from JSON, not
        // from any in-memory state of the previous instance.
        val afterRestart = api(file).getTodayStops().first { it.id == "stp_1001" }
        assertEquals("DELIVERED", afterRestart.status)
        assertEquals("Asha", afterRestart.recipientName)
    }

    @Test
    fun a_second_edit_with_a_new_requestId_is_applied() = runTest {
        val api = api(freshFile())
        val delivered = api.updateStop("stp_1001", update("DELIVERED", "r1", recipient = "Asha"))
        val failed = api.updateStop("stp_1001", update("FAILED", "r2"))

        assertNotEquals(delivered.status, failed.status)
        assertEquals("FAILED", api.getTodayStops().first { it.id == "stp_1001" }.status)
    }
}
