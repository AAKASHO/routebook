package com.avathon.routebook.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.avathon.routebook.domain.FailureReason
import com.avathon.routebook.domain.StopStatus
import com.avathon.routebook.domain.SyncState

/**
 * Room row for a stop. This is the single source of truth: screens read only from here.
 *
 * The first block of fields is the data the server owns. The second block is local sync
 * bookkeeping that never leaves the device:
 *  - [syncState]        SYNCED = matches server, PENDING = local change not yet pushed
 *  - [pendingRequestId] stable idempotency key for the queued change; reused on every retry
 *  - [clientUpdatedAt]  when the courier made the change
 *  - [syncAttempts]     how many times the push has failed (drives retry-feedback UI)
 *  - [localRevision]    bumped on every local edit. A push remembers the revision it sent and is
 *                       only acknowledged if the row is still at that revision, so an edit made
 *                       while a push is in flight is never overwritten by the older result.
 *
 * [note] and [failureNote] are two different things and live in two columns on purpose:
 *  - [note]        the server-owned delivery instruction ("Leave with security"). The courier
 *                  never edits it; it is only ever set from a server snapshot.
 *  - [failureNote] the courier's own free-text note when a delivery fails (required for OTHER).
 * Sharing one column meant marking a stop failed overwrote its delivery instruction.
 */
@Entity(tableName = "stops")
data class StopEntity(
    @PrimaryKey val id: String,
    val sequence: Int,
    val customerName: String,
    val phone: String,
    val addressLine: String,
    val city: String,
    val postcode: String,
    val parcels: Int,
    val note: String?,
    val status: StopStatus,
    val recipientName: String?,
    val failureReason: FailureReason?,
    @ColumnInfo(defaultValue = "NULL") val failureNote: String? = null,
    val serverUpdatedAt: String,
    val syncState: SyncState = SyncState.SYNCED,
    val pendingRequestId: String? = null,
    val clientUpdatedAt: Long? = null,
    val syncAttempts: Int = 0,
    @ColumnInfo(defaultValue = "0") val localRevision: Int = 0,
)
