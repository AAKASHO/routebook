package com.avathon.routebook.util

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Reports connectivity two ways:
 *  - [isOnline] a synchronous check the fake API uses to decide whether to throw IOException.
 *  - [online]   a Flow the UI collects to show / hide the offline banner.
 *
 * One app-lifetime callback on the *default* network feeds a StateFlow, so the value is always
 * the latest known state when a screen starts collecting. State is derived from the callback's own
 * arguments, not from re-reading [ConnectivityManager.activeNetwork]: inside onLost the active
 * network can still be the one that is going away, which left the banner hidden while offline.
 * [recheck] re-reads the system state and is called when the app returns to the foreground,
 * because callbacks are not guaranteed to be delivered while the process is in the background.
 */
class ConnectivityObserver(private val cm: ConnectivityManager) {

    private val state = MutableStateFlow(isOnline())

    val online: Flow<Boolean> = state

    init {
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                state.value = caps.isUsable()
            }

            // A default-network callback reports a loss only when no network is left to fall back on.
            override fun onLost(network: Network) {
                state.value = false
            }
        })
    }

    fun isOnline(): Boolean {
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.isUsable()
    }

    /** Re-read the system state, e.g. on returning to the foreground. */
    fun recheck() {
        state.value = isOnline()
    }

    private fun NetworkCapabilities.isUsable() =
        hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
