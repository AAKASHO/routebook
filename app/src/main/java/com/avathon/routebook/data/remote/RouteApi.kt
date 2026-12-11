package com.avathon.routebook.data.remote

/**
 * The only surface the app talks to the "server" through. The real implementation
 * ([FakeRouteApi]) behaves like a slow, unreliable network. The app never reads the
 * fake's storage directly — only these two calls.
 */
interface RouteApi {
    // GET /routes/today/stops
    suspend fun getTodayStops(): List<StopDto>

    // PATCH /stops/{id}
    suspend fun updateStop(id: String, body: StopUpdateDto): StopDto
}
