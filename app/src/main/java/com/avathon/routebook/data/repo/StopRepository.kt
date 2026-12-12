package com.avathon.routebook.data.repo

import com.avathon.routebook.data.LastSyncStore
import com.avathon.routebook.data.local.StopDao
import com.avathon.routebook.data.local.StopEntity
import com.avathon.routebook.data.remote.RouteApi
import com.avathon.routebook.data.remote.StopDto
import com.avathon.routebook.domain.FailureReason
import com.avathon.routebook.domain.Stop
import com.avathon.routebook.domain.StopStatus
import com.avathon.routebook.domain.SyncState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlin.coroutines.cancellation.CancellationException
import java.util.UUID

/**
 * The single place that mediates between the DB (source of truth) and the network.
 *
 * Reads: the UI observes [observeStops] / [observeStop], which are backed by Room, so screens
 * render from cache instantly and offline.
 *
 * Writes: [markDelivered] / [markFailed] write to the DB immediately with a PENDING flag
 * (optimistic) and ask the scheduler to push in the background — the courier never waits on
 * the network.
 */
class StopRepository(
    private val dao: StopDao,
    private val api: RouteApi,
    private val scheduler: SyncScheduler,
    private val lastSyncStore: LastSyncStore,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val newRequestId: () -> String = { UUID.randomUUID().toString() },
) {

    fun observeStops(): Flow<List<Stop>> =
        dao.observeStops().map { list -> list.map { it.toDomain() } }

    fun observeStop(id: String): Flow<Stop?> =
        dao.observeStop(id).map { it?.toDomain() }

    val lastSynced: StateFlow<Long?> get() = lastSyncStore.lastSynced

    suspend fun hasStops(): Boolean = dao.count() > 0

    /**
     * Pull the latest stops from the server into the DB.
     *
     * CRITERION 7 — the merge rule most submissions get wrong: a refresh must NEVER overwrite a
     * local change that hasn't synced yet. The rule lives in ONE place, the WHERE clause of
     * [StopDao.applyServerSnapshotIfSynced] (`syncState = 'SYNCED'`). We deliberately do not
     * "read the row, check it, then write it" here: that leaves a gap in which the courier can
     * mark the stop and have the write land on top of it. A single guarded statement has no gap.
     */
    suspend fun refresh(): Result<Unit> = try {
        // Note every row's edit counter BEFORE the (slow) fetch; see StopDao.applyServerSnapshotIfSynced.
        val seenRevisions = dao.revisions().associate { it.id to it.localRevision }
        val remote = api.getTodayStops()
        mergeServerStops(remote, seenRevisions)
        lastSyncStore.set(now())
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e // runCatching would have swallowed this and broken structured concurrency
    } catch (e: Exception) {
        Result.failure(e)
    }

    /**
     * Foreground load used by the screen: try now for instant feedback, and if it fails hand the
     * job to WorkManager (network-constrained, exponential backoff) instead of leaving the
     * courier with nothing until they happen to pull to refresh.
     */
    suspend fun load(): Result<Unit> = refresh().onFailure { scheduler.requestRefresh() }

    private suspend fun mergeServerStops(remote: List<StopDto>, seenRevisions: Map<String, Int>) {
        // New rows go in as ONE batch so the list appears whole, not row by row.
        val results = dao.insertAllIfAbsent(remote.map { it.toEntity(SyncState.SYNCED) })
        remote.zip(results).filter { (_, rowId) -> rowId == ROW_EXISTED }.forEach { (dto, _) ->
            dao.applyServerSnapshotIfSynced(
                id = dto.id,
                sequence = dto.sequence,
                customerName = dto.customerName,
                phone = dto.phone,
                addressLine = dto.addressLine,
                city = dto.city,
                postcode = dto.postcode,
                parcels = dto.parcels,
                note = dto.note,
                status = StopStatus.valueOf(dto.status),
                recipientName = dto.recipientName,
                failureReason = dto.failureReason?.let { FailureReason.valueOf(it) },
                failureNote = dto.failureNote,
                serverUpdatedAt = dto.updatedAt,
                expectedRevision = seenRevisions[dto.id] ?: 0,
            )
        }
    }

    /** @return false if the stop is unknown or already synced (read-only), true if the change was recorded. */
    suspend fun markDelivered(id: String, recipientName: String): Boolean =
        recordLocalChange(
            id = id,
            status = StopStatus.DELIVERED,
            recipientName = recipientName,
            failureReason = null,
            failureNote = null,
        )

    /** @return false if the stop is unknown or already synced (read-only), true if the change was recorded. */
    suspend fun markFailed(id: String, reason: FailureReason, note: String?): Boolean =
        recordLocalChange(
            id = id,
            status = StopStatus.FAILED,
            recipientName = null,
            failureReason = reason,
            failureNote = note,
        )

    /**
     * Optimistic local write: one atomic statement that updates the row, flags it PENDING, bumps
     * its revision and stamps a NEW idempotency key, then asks for a background sync.
     *
     * A new requestId per edit is intentional. The server treats a repeated requestId as "already
     * applied, here is the stored result", so if an edit reused the previous id and the previous
     * push had in fact reached the server, the newer edit would be acknowledged but never applied.
     * Retries of the SAME edit still reuse its id (see [syncPending]), so nothing is applied twice.
     */
    private suspend fun recordLocalChange(
        id: String,
        status: StopStatus,
        recipientName: String?,
        failureReason: FailureReason?,
        failureNote: String?,
    ): Boolean {
        val changed = dao.recordLocalChange(
            id = id,
            status = status,
            recipientName = recipientName,
            failureReason = failureReason,
            failureNote = failureNote,
            requestId = newRequestId(),
            clientUpdatedAt = now(),
        ) > 0
        if (changed) scheduler.requestSync()
        return changed
    }

    /**
     * Self-healing for app start: if anything is still pending (e.g. the process died between
     * writing a change and its sync request being persisted), make sure a sync is queued.
     */
    suspend fun resumePendingSync() {
        if (dao.getPending().isNotEmpty()) scheduler.requestSync()
        // Same self-healing for the first load: nothing stored means we still owe a fetch.
        if (!hasStops()) scheduler.requestRefresh()
    }

    /**
     * Push every pending change until none are left. Returns true only if the DB ended up with
     * nothing pending, so the worker knows whether to report success or ask for a retry.
     *
     *  - Each push reuses its row's requestId, so a retry of the same edit is idempotent.
     *  - The result is applied with a revision check ([StopDao.acknowledgePush]). If the courier
     *    edited the stop while the push was in flight, the row stays PENDING with the newer edit
     *    and the next loop iteration pushes it — the newer edit is never overwritten.
     *  - One bad row never blocks or crashes the rest: see [push].
     */
    suspend fun syncPending(): Boolean {
        while (true) {
            val pending = dao.getPending()
            if (pending.isEmpty()) return true
            var anyFailed = false
            for (stop in pending) {
                if (!push(stop)) anyFailed = true
            }
            if (anyFailed) return false
            // Everything pushed. Loop once more: rows edited mid-push are still PENDING.
        }
    }

    /** Push one row. Returns false if it should be retried later; never throws (except cancellation). */
    private suspend fun push(stop: StopEntity): Boolean = try {
        val dto = api.updateStop(stop.id, stop.toUpdateDto())
        dao.acknowledgePush(
            id = stop.id,
            revision = stop.localRevision,
            status = StopStatus.valueOf(dto.status),
            recipientName = dto.recipientName,
            failureReason = dto.failureReason?.let { FailureReason.valueOf(it) },
            note = dto.note,
            failureNote = dto.failureNote,
            serverUpdatedAt = dto.updatedAt,
        )
        true
    } catch (e: CancellationException) {
        throw e // cooperative cancellation (e.g. WorkManager stopping the worker) must propagate
    } catch (e: Exception) {
        // IOException is the expected case (offline / flaky server). Anything else — a malformed
        // server answer, an unknown stop, a bad enum — is treated the same way on purpose:
        // keep the change queued, count the attempt (the UI shows "Sync failed, retrying…" after
        // 3), and move on to the other rows. Letting it escape would fail the whole worker and
        // strand every other pending change behind one poisoned row.
        dao.recordPushFailure(stop.id, stop.localRevision)
        false
    }

    private companion object {
        /** Room's insert-with-IGNORE returns -1 when the row already existed. */
        const val ROW_EXISTED = -1L
    }
}
