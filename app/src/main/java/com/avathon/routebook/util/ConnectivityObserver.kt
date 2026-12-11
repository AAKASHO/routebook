package com.avathon.routebook.util

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Reports connectivity two ways:
 *  - [isOnline] a synchronous check the fake API uses to decide whether to throw IOException.
 *  - [online]   a Flow for the UI. It is cold: every collection registers its own callback, first
 *               emits the real current state, then follows changes, and unregisters when collection
 *               stops. Collected with lifecycle awareness, it therefore listens only while the screen
 *               is visible and always starts from a fresh read, never a value left over from before
 *               the app was backgrounded. Background work does not use this: WorkManager's CONNECTED
 *               constraint covers it.
 *
 * Changes are derived from the callback's own arguments, not by re-reading activeNetwork: inside
 * onLost the active network can still be the one going away.
 */
class ConnectivityObserver(private val cm: ConnectivityManager) {

    fun isOnline(): Boolean {
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.isUsable()
    }

    val online: Flow<Boolean> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                trySend(caps.isUsable())
            }

            // A default-network callback reports a loss only when no network is left to fall back on.
            override fun onLost(network: Network) {
                trySend(false)
            }
        }
        cm.registerDefaultNetworkCallback(callback)
        trySend(isOnline()) // after registering, so a change in between is not missed
        awaitClose { cm.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    private fun NetworkCapabilities.isUsable() =
        hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
