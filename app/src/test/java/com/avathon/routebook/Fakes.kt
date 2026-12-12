package com.avathon.routebook

import com.avathon.routebook.data.LastSyncStore
import com.avathon.routebook.data.local.RowRevision
import com.avathon.routebook.data.local.StopDao
import com.avathon.routebook.data.local.StopEntity
import com.avathon.routebook.data.remote.RouteApi
import com.avathon.routebook.data.remote.StopDto
import com.avathon.routebook.data.remote.StopUpdateDto
import com.avathon.routebook.data.repo.SyncScheduler
import com.avathon.routebook.domain.FailureReason
import com.avathon.routebook.domain.StopStatus
import com.avathon.routebook.domain.SyncState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.io.IOException

/**
 * In-memory [StopDao] for JVM unit tests. Each write mirrors the corresponding guarded SQL
 * statement in the real DAO (same WHERE clause, same effect). The real SQL itself is verified
 * against a real Room database in `StopDaoTest`, so this fake and the DAO cannot drift silently.
 */
class FakeStopDao : StopDao {
    private val state = MutableStateFlow<Map<String, StopEntity>>(emptyMap())

    /** Test-only, non-suspend pre-seed: drops rows straight into the backing state. */
    fun seed(vararg stops: StopEntity) {
        state.value = state.value + stops.associateBy { it.id }
    }

    override fun observeStops(): Flow<List<StopEntity>> =
        state.map { it.values.sortedBy { s -> s.sequence } }

    override fun observeStop(id: String): Flow<StopEntity?> = state.map { it[id] }

    override suspend fun getStop(id: String): StopEntity? = state.value[id]

    override suspend fun getPending(): List<StopEntity> =
        state.value.values.filter { it.syncState == SyncState.PENDING }
            .sortedBy { it.clientUpdatedAt ?: 0L }

    override suspend fun revisions(): List<RowRevision> =
        state.value.values.map { RowRevision(it.id, it.localRevision) }

    override suspend fun count(): Int = state.value.size

    override suspend fun insertIfAbsent(stop: StopEntity): Long {
        var inserted = false
        state.update { current ->
            if (stop.id in current) {
                inserted = false
                current
            } else {
                inserted = true
                current + (stop.id to stop)
            }
        }
        return if (inserted) 1L else -1L
    }

    override suspend fun insertAllIfAbsent(stops: List<StopEntity>): List<Long> {
        var results = emptyList<Long>()
        state.update { current ->
            var next = current
            results = stops.map { stop ->
                if (stop.id in next) -1L else { next = next + (stop.id to stop); 1L }
            }
            next
        }
        return results
    }

    override suspend fun applyServerSnapshotIfSynced(
        id: String, sequence: Int, customerName: String, phone: String, addressLine: String,
        city: String, postcode: String, parcels: Int, note: String?, status: StopStatus,
        recipientName: String?, failureReason: FailureReason?, failureNote: String?,
        serverUpdatedAt: String, expectedRevision: Int,
    ): Int = changeRow(id, where = { it.syncState == SyncState.SYNCED && it.localRevision == expectedRevision }) {
        it.copy(
            sequence = sequence, customerName = customerName, phone = phone,
            addressLine = addressLine, city = city, postcode = postcode, parcels = parcels,
            note = note, status = status, recipientName = recipientName,
            failureReason = failureReason, failureNote = failureNote, serverUpdatedAt = serverUpdatedAt,
        )
    }

    override suspend fun recordLocalChange(
        id: String, status: StopStatus, recipientName: String?, failureReason: FailureReason?,
        failureNote: String?, requestId: String, clientUpdatedAt: Long,
    ): Int = changeRow(
        id,
        where = { it.status == StopStatus.PENDING || it.syncState == SyncState.PENDING },
    ) {
        it.copy(
            status = status, recipientName = recipientName, failureReason = failureReason,
            failureNote = failureNote, // delivery note deliberately left untouched
            syncState = SyncState.PENDING, pendingRequestId = requestId,
            clientUpdatedAt = clientUpdatedAt, syncAttempts = 0,
            localRevision = it.localRevision + 1,
        )
    }

    override suspend fun acknowledgePush(
        id: String, revision: Int, status: StopStatus, recipientName: String?,
        failureReason: FailureReason?, note: String?, failureNote: String?, serverUpdatedAt: String,
    ): Int = changeRow(id, where = { it.localRevision == revision }) {
        it.copy(
            status = status, recipientName = recipientName, failureReason = failureReason,
            note = note, failureNote = failureNote, serverUpdatedAt = serverUpdatedAt,
            syncState = SyncState.SYNCED, pendingRequestId = null, clientUpdatedAt = null,
            syncAttempts = 0,
        )
    }

    override suspend fun recordPushFailure(id: String, revision: Int): Int = changeRow(
        id,
        where = { it.localRevision == revision && it.syncState == SyncState.PENDING },
    ) { it.copy(syncAttempts = it.syncAttempts + 1) }

    private fun changeRow(
        id: String,
        where: (StopEntity) -> Boolean,
        change: (StopEntity) -> StopEntity,
    ): Int {
        var changed = 0
        state.update { current ->
            val row = current[id]
            if (row != null && where(row)) {
                changed = 1
                current + (id to change(row))
            } else {
                changed = 0
                current
            }
        }
        return changed
    }
}

/**
 * Wraps a DAO and runs [beforeServerWrite] immediately before a server snapshot is written.
 * Used to reproduce "the courier marks the stop in the gap between checking and writing".
 */
class InterleavingDao(
    private val delegate: StopDao,
    var beforeServerWrite: suspend () -> Unit = {},
) : StopDao by delegate {
    override suspend fun insertIfAbsent(stop: StopEntity): Long {
        beforeServerWrite()
        return delegate.insertIfAbsent(stop)
    }

    override suspend fun insertAllIfAbsent(stops: List<StopEntity>): List<Long> {
        beforeServerWrite()
        return delegate.insertAllIfAbsent(stops)
    }

    override suspend fun applyServerSnapshotIfSynced(
        id: String, sequence: Int, customerName: String, phone: String, addressLine: String,
        city: String, postcode: String, parcels: Int, note: String?, status: StopStatus,
        recipientName: String?, failureReason: FailureReason?, failureNote: String?,
        serverUpdatedAt: String, expectedRevision: Int,
    ): Int {
        beforeServerWrite()
        return delegate.applyServerSnapshotIfSynced(
            id, sequence, customerName, phone, addressLine, city, postcode, parcels, note,
            status, recipientName, failureReason, failureNote, serverUpdatedAt, expectedRevision,
        )
    }
}

/** A DAO whose reads blow up — used to prove the worker survives infrastructure errors. */
class ExplodingDao : StopDao by FakeStopDao() {
    override suspend fun getPending(): List<StopEntity> = throw IllegalStateException("db is on fire")
}

/**
 * Configurable fake API. Like the real fake server it is idempotent on requestId, so tests
 * can tell "applied once" from "applied twice" and "applied" from "acknowledged but ignored".
 */
class TestRouteApi(stops: List<StopDto> = emptyList()) : RouteApi {

    /** The server's current data, keyed by id. */
    val serverStops: MutableMap<String, StopDto> = stops.associateBy { it.id }.toMutableMap()
    /** Every request that reached the server and was applied or replayed (failed attempts excluded). */
    val updates = mutableListOf<Pair<String, StopUpdateDto>>()
    /** The requestId of every attempt, including ones that failed — to check retries reuse the key. */
    val attemptedRequestIds = mutableListOf<String>()
    private val processed = mutableMapOf<String, StopDto>()

    var failUpdates = false
    /** Makes the stop-list fetch fail with an IOException (offline / flaky server). */
    var failFetch = false
    /** Stop ids whose update fails with a NON-IO exception (a "poison" row). */
    val poisonIds = mutableSetOf<String>()
    /** Runs after the server applied an update but before the client sees the response. */
    var duringUpdate: (suspend (id: String) -> Unit)? = null
    /** Runs while the stop list is being fetched, i.e. during the network round trip. */
    var duringFetch: (suspend () -> Unit)? = null

    override suspend fun getTodayStops(): List<StopDto> {
        if (failFetch) throw IOException("injected fetch failure")
        val snapshot = serverStops.values.toList()
        duringFetch?.invoke()
        return snapshot
    }

    override suspend fun updateStop(id: String, body: StopUpdateDto): StopDto {
        attemptedRequestIds += body.requestId
        if (failUpdates) throw IOException("injected failure")
        if (id in poisonIds) throw IllegalStateException("malformed server response")
        updates += id to body

        val result = processed.getOrPut(body.requestId) {
            val base = serverStops.getValue(id)
            base.copy(
                status = body.status,
                recipientName = body.recipientName,
                failureReason = body.failureReason,
                failureNote = body.failureNote, // delivery note is the server's; an update never carries it
                updatedAt = "server-time",
            ).also { serverStops[id] = it }
        }
        duringUpdate?.invoke(id)
        return result
    }
}

class RecordingSyncScheduler : SyncScheduler {
    var count = 0
    var refreshCount = 0
    override fun requestSync() { count++ }
    override fun requestRefresh() { refreshCount++ }
}

class FakeLastSyncStore : LastSyncStore {
    private val flow = MutableStateFlow<Long?>(null)
    override val lastSynced = flow
    override fun set(epochMillis: Long) { flow.value = epochMillis }
}

/** Builders used across tests. */
fun stopEntity(
    id: String,
    sequence: Int,
    status: StopStatus = StopStatus.PENDING,
    syncState: SyncState = SyncState.SYNCED,
    pendingRequestId: String? = null,
    recipientName: String? = null,
    failureReason: FailureReason? = null,
    syncAttempts: Int = 0,
    localRevision: Int = 0,
    note: String? = null,
    failureNote: String? = null,
) = StopEntity(
    id = id, sequence = sequence, customerName = "Name $sequence", phone = "+91 90000 0000$sequence",
    addressLine = "Addr $sequence", city = "City", postcode = "560001", parcels = 1, note = note,
    status = status, recipientName = recipientName, failureReason = failureReason,
    failureNote = failureNote, serverUpdatedAt = "t0", syncState = syncState,
    pendingRequestId = pendingRequestId,
    clientUpdatedAt = if (syncState == SyncState.PENDING) 1L else null, syncAttempts = syncAttempts,
    localRevision = localRevision,
)

fun stopDto(id: String, sequence: Int, status: String = "PENDING", note: String? = null) = StopDto(
    id = id, sequence = sequence, customerName = "Name $sequence", phone = "+91 90000 0000$sequence",
    addressLine = "Addr $sequence", city = "City", postcode = "560001", parcels = 1, note = note,
    status = status, updatedAt = "t-server",
)
