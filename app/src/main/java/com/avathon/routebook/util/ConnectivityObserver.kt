package com.avathon.routebook.util

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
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
        return caps.isUsableForServer()
    }

    val online: Flow<Boolean> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                trySend(caps.isUsableForServer())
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

}

/**
 * "Usable" means a network that can plausibly reach the server, treated optimistically:
 *
 *  - Requires NET_CAPABILITY_INTERNET — the network is meant to carry internet traffic.
 *  - Rejects a captive portal (NET_CAPABILITY_CAPTIVE_PORTAL): there is a sign-in wall in the
 *    way, so our requests cannot get through until the user clears it.
 *  - Rejects a suspended link (absence of NET_CAPABILITY_NOT_SUSPENDED, API 28+): data is
 *    paused (e.g. a voice call on 2G), so nothing will go out right now.
 *
 * It deliberately does NOT require NET_CAPABILITY_VALIDATED. Validation is the system's own
 * internet probe, which lags a reconnect by seconds and is re-run on every network change.
 * Gating on it reported a false "offline" for that whole window and flapped the banner on each
 * reconnect. We would rather let a request go and learn from an actual IOException than declare
 * the courier offline while the network is, in practice, already back.
 *
 * Top-level and internal so it can be unit-tested directly against a [NetworkCapabilities], without
 * also having to fake ConnectivityManager's active-network plumbing.
 */
internal fun NetworkCapabilities.isUsableForServer(): Boolean {
    if (!hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
    if (hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
        !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
    ) {
        return false
    }
    return true
}
