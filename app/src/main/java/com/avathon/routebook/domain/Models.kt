package com.avathon.routebook.domain

/** Delivery status of a stop. Mirrors the server's status enum. */
enum class StopStatus { PENDING, DELIVERED, FAILED }

/** Fixed list of failure reasons the courier can pick from. */
enum class FailureReason { NOBODY_HOME, WRONG_ADDRESS, REFUSED, OTHER }

/** Whether the local row matches the server (SYNCED) or has a change not yet pushed (PENDING). */
enum class SyncState { SYNCED, PENDING }

/**
 * Domain model the UI works with. Deliberately free of Room / network types so the
 * screens never depend on storage or transport details.
 */
data class Stop(
    val id: String,
    val sequence: Int,
    val customerName: String,
    val phone: String,
    val addressLine: String,
    val city: String,
    val postcode: String,
    val parcels: Int,
    /** Server-owned delivery instruction, shown read-only. Never carries a failure note. */
    val note: String?,
    val status: StopStatus,
    val recipientName: String?,
    val failureReason: FailureReason?,
    /** The courier's free-text note recorded when a delivery failed. */
    val failureNote: String?,
    val syncState: SyncState,
    val syncAttempts: Int,
) {
    /** A change exists locally that hasn't reached the server yet. */
    val isPendingSync: Boolean get() = syncState == SyncState.PENDING

    /** Editable until the change has synced; after that the stop is read-only. */
    val isEditable: Boolean get() = status == StopStatus.PENDING || syncState == SyncState.PENDING

    /** Optional extra: show "sync failed, retrying" once a push has failed a few times. */
    val isRetrying: Boolean get() = syncState == SyncState.PENDING && syncAttempts >= 3
}
