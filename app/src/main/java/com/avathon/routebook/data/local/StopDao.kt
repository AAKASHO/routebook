package com.avathon.routebook.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.avathon.routebook.domain.FailureReason
import com.avathon.routebook.domain.StopStatus
import kotlinx.coroutines.flow.Flow

/**
 * Persistence for stops.
 *
 * Every write below is ONE SQL statement whose WHERE clause carries the invariant it protects.
 * SQLite runs a single statement atomically, so there is no read-modify-write window in which a
 * concurrent writer (UI edit, background push, refresh) can be silently overwritten. That is why
 * there is deliberately no blanket `update(entity)` / `upsert(entity)` here: replacing a whole
 * row from a stale copy is exactly how local changes get lost.
 */
@Dao
interface StopDao {

    @Query("SELECT * FROM stops ORDER BY sequence ASC")
    fun observeStops(): Flow<List<StopEntity>>

    @Query("SELECT * FROM stops WHERE id = :id")
    fun observeStop(id: String): Flow<StopEntity?>

    @Query("SELECT * FROM stops WHERE id = :id")
    suspend fun getStop(id: String): StopEntity?

    // Enum is stored as its name, so PENDING matches SyncState.PENDING.
    @Query("SELECT * FROM stops WHERE syncState = 'PENDING' ORDER BY clientUpdatedAt ASC")
    suspend fun getPending(): List<StopEntity>

    /** Each row's edit counter right now. A refresh takes this BEFORE it fetches (see [applyServerSnapshotIfSynced]). */
    @Query("SELECT id, localRevision FROM stops")
    suspend fun revisions(): List<RowRevision>

    @Query("SELECT COUNT(*) FROM stops")
    suspend fun count(): Int

    // ---- Server -> DB -------------------------------------------------------------------

    /** First sight of a stop. Never touches an existing row. Returns the row id, or -1 if it existed. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(stop: StopEntity): Long

    /**
     * Batch form of [insertIfAbsent]: one transaction, so observers see ONE change (the whole list
     * appearing at once) instead of a dozen. Returns one row id per input, -1 where it existed.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIfAbsent(stops: List<StopEntity>): List<Long>

    /**
     * Apply a server snapshot to an existing row, but ONLY if the row has no unsynced local change.
     * This WHERE clause is the merge rule: a refresh can never overwrite a PENDING row, even if
     * the courier marks the stop between "check" and "write" (there is no gap — it is one statement).
     *
     * Two guards, both in the one statement:
     *  - `syncState = 'SYNCED'`: never overwrite a change that has not reached the server.
     *  - `localRevision = :expectedRevision`: the revision the caller saw BEFORE it fetched. If the
     *    courier edited the row at any point since (even if that edit has since been pushed and the
     *    row is SYNCED again), the snapshot is older than the row and is discarded. Without this a
     *    slow fetch could carry "PENDING" back over a Delivered that synced in the meantime.
     * Returns the number of rows changed (0 = row was PENDING, newer than the snapshot, or unknown).
     */
    @Query(
        """
        UPDATE stops SET
            sequence = :sequence, customerName = :customerName, phone = :phone,
            addressLine = :addressLine, city = :city, postcode = :postcode, parcels = :parcels,
            note = :note, status = :status, recipientName = :recipientName,
            failureReason = :failureReason, failureNote = :failureNote, serverUpdatedAt = :serverUpdatedAt
        WHERE id = :id AND syncState = 'SYNCED' AND localRevision = :expectedRevision
        """
    )
    suspend fun applyServerSnapshotIfSynced(
        id: String,
        sequence: Int,
        customerName: String,
        phone: String,
        addressLine: String,
        city: String,
        postcode: String,
        parcels: Int,
        note: String?,
        status: StopStatus,
        recipientName: String?,
        failureReason: FailureReason?,
        failureNote: String?,
        serverUpdatedAt: String,
        expectedRevision: Int,
    ): Int

    // ---- Courier -> DB ------------------------------------------------------------------

    /**
     * Record a local change: new status, PENDING, a FRESH [requestId] and a bumped revision.
     * A new requestId per edit is deliberate — the server treats a repeated requestId as "already
     * applied", so reusing one across edits would make it ignore the newer edit.
     * [failureNote] is set outright (including back to null when marking delivered); the delivery
     * [StopEntity.note] is deliberately NOT touched here — the courier never edits it, so a failure
     * can no longer clobber a stop's delivery instruction. Guarded by the read-only rule: a stop
     * that is already synced as Delivered/Failed cannot be changed. Returns rows changed (0 = rejected).
     */
    @Query(
        """
        UPDATE stops SET
            status = :status, recipientName = :recipientName, failureReason = :failureReason,
            failureNote = :failureNote,
            syncState = 'PENDING', pendingRequestId = :requestId, clientUpdatedAt = :clientUpdatedAt,
            syncAttempts = 0, localRevision = localRevision + 1
        WHERE id = :id AND (status = 'PENDING' OR syncState = 'PENDING')
        """
    )
    suspend fun recordLocalChange(
        id: String,
        status: StopStatus,
        recipientName: String?,
        failureReason: FailureReason?,
        failureNote: String?,
        requestId: String,
        clientUpdatedAt: Long,
    ): Int

    // ---- Push results -------------------------------------------------------------------

    /**
     * The server accepted the push of revision [revision]. Mark the row SYNCED with the server's
     * answer ONLY IF the row is still at that revision. If the courier edited it while the push was
     * in flight, the revision has moved on, this matches nothing, and the newer edit stays PENDING
     * (with its own requestId) for the next push. Returns rows changed (0 = superseded).
     */
    @Query(
        """
        UPDATE stops SET
            status = :status, recipientName = :recipientName, failureReason = :failureReason,
            note = :note, failureNote = :failureNote, serverUpdatedAt = :serverUpdatedAt,
            syncState = 'SYNCED', pendingRequestId = NULL, clientUpdatedAt = NULL, syncAttempts = 0
        WHERE id = :id AND localRevision = :revision
        """
    )
    suspend fun acknowledgePush(
        id: String,
        revision: Int,
        status: StopStatus,
        recipientName: String?,
        failureReason: FailureReason?,
        note: String?,
        failureNote: String?,
        serverUpdatedAt: String,
    ): Int

    /** A push of revision [revision] failed. Bumps only the counter — never rewrites the row. */
    @Query(
        """
        UPDATE stops SET syncAttempts = syncAttempts + 1
        WHERE id = :id AND localRevision = :revision AND syncState = 'PENDING'
        """
    )
    suspend fun recordPushFailure(id: String, revision: Int): Int
}

/** Projection for [StopDao.revisions]. */
data class RowRevision(val id: String, val localRevision: Int)
