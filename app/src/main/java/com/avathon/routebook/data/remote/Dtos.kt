package com.avathon.routebook.data.remote

import kotlinx.serialization.Serializable

/** A stop exactly as the server returns it. Status/reason are strings here to mirror the JSON. */
@Serializable
data class StopDto(
    val id: String,
    val sequence: Int,
    val customerName: String,
    val phone: String,
    val addressLine: String,
    val city: String,
    val postcode: String,
    val parcels: Int,
    val note: String? = null,
    val status: String,
    val recipientName: String? = null,
    val failureReason: String? = null,
    val updatedAt: String,
)

/** Body of a PATCH /stops/{id}. requestId is the idempotency key. */
@Serializable
data class StopUpdateDto(
    val requestId: String,
    val status: String,
    val recipientName: String? = null,
    val failureReason: String? = null,
    val note: String? = null,
    val clientUpdatedAt: String,
)
