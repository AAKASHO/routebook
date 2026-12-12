package com.avathon.routebook.data.repo

import com.avathon.routebook.data.local.StopEntity
import com.avathon.routebook.data.remote.StopDto
import com.avathon.routebook.data.remote.StopUpdateDto
import com.avathon.routebook.domain.FailureReason
import com.avathon.routebook.domain.Stop
import com.avathon.routebook.domain.StopStatus
import com.avathon.routebook.domain.SyncState
import java.time.Instant

// --- Server -> DB ---
fun StopDto.toEntity(syncState: SyncState): StopEntity = StopEntity(
    id = id,
    sequence = sequence,
    customerName = customerName,
    phone = phone,
    addressLine = addressLine,
    city = city,
    postcode = postcode,
    parcels = parcels,
    note = note,
    status = StopStatus.valueOf(status),
    recipientName = recipientName,
    failureReason = failureReason?.let { FailureReason.valueOf(it) },
    failureNote = failureNote,
    serverUpdatedAt = updatedAt,
    syncState = syncState,
    pendingRequestId = null,
    clientUpdatedAt = null,
    syncAttempts = 0,
)

// --- DB -> domain (what the UI sees) ---
fun StopEntity.toDomain(): Stop = Stop(
    id = id,
    sequence = sequence,
    customerName = customerName,
    phone = phone,
    addressLine = addressLine,
    city = city,
    postcode = postcode,
    parcels = parcels,
    note = note,
    status = status,
    recipientName = recipientName,
    failureReason = failureReason,
    failureNote = failureNote,
    syncState = syncState,
    syncAttempts = syncAttempts,
)

// --- Pending local change -> update body for the server ---
fun StopEntity.toUpdateDto(): StopUpdateDto = StopUpdateDto(
    requestId = requireNotNull(pendingRequestId) { "pending row must carry a requestId" },
    status = status.name,
    recipientName = recipientName,
    failureReason = failureReason?.name,
    failureNote = failureNote,
    clientUpdatedAt = Instant.ofEpochMilli(clientUpdatedAt ?: System.currentTimeMillis()).toString(),
)
