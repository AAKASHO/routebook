package com.avathon.routebook.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlin.random.Random

/**
 * A fake server that lives inside the app and behaves like a slow, flaky network.
 *
 * Rules implemented (from the brief):
 *  - 600..1500 ms delay on every call.
 *  - ~1 in 5 calls fail with IOException.
 *  - When the device has no network it throws IOException, so airplane mode affects it
 *    exactly like a real API would.
 *  - Its state is persisted to its OWN json file in filesDir (NOT the Room DB) and survives
 *    app restarts.
 *  - requestId is an idempotency key: the same requestId applied twice returns the stored
 *    result and does not apply the change again.
 *
 * A [Mutex] serialises access so concurrent calls can't corrupt the file.
 */
class FakeRouteApi(
    private val file: File,
    private val isOnline: () -> Boolean,
    private val random: Random = Random.Default,
) : RouteApi {

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val mutex = Mutex()

    @Serializable
    private data class ServerState(
        val stops: MutableList<StopDto>,
        val processed: MutableMap<String, StopDto> = mutableMapOf(),
    )

    // File IO + JSON happen off the main thread, like a real network client would: the callers
    // (view models, the worker) may be on Main, and decoding/writing the file there drops frames.
    override suspend fun getTodayStops(): List<StopDto> = mutex.withLock {
        simulateNetwork()
        withContext(Dispatchers.IO) { load().stops.toList() }
    }

    override suspend fun updateStop(id: String, body: StopUpdateDto): StopDto = mutex.withLock {
        simulateNetwork()
        withContext(Dispatchers.IO) { applyUpdate(id, body) }
    }

    private fun applyUpdate(id: String, body: StopUpdateDto): StopDto {
        val state = load()

        // Idempotency: if we've already applied this requestId, return the stored result.
        state.processed[body.requestId]?.let { return it }

        val index = state.stops.indexOfFirst { it.id == id }
        require(index >= 0) { "Unknown stop id=$id" }

        val updated = state.stops[index].copy(
            status = body.status,
            recipientName = body.recipientName,
            failureReason = body.failureReason,
            // The delivery note is the server's; a courier update never carries it, so it is left
            // untouched. The courier's failure note has its own field.
            failureNote = body.failureNote,
            updatedAt = Instant.now().toString(),
        )
        state.stops[index] = updated
        state.processed[body.requestId] = updated
        save(state)
        return updated
    }

    /** Delay + failure injection + airplane-mode behaviour, before any "server" work. */
    private suspend fun simulateNetwork() {
        delay(random.nextLong(600, 1500))
        if (!isOnline()) throw IOException("No network connection")
        if (random.nextInt(5) == 0) throw IOException("Server temporarily unavailable")
    }

    private fun load(): ServerState {
        if (!file.exists()) {
            val seeded = ServerState(stops = SeedData.stops().toMutableList())
            save(seeded)
            return seeded
        }
        return json.decodeFromString(ServerState.serializer(), file.readText())
    }

    private fun save(state: ServerState) {
        file.writeText(json.encodeToString(state))
    }
}
