package com.avathon.routebook.util

import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL
import android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
import android.net.NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED
import android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * The server-reachability predicate behind [ConnectivityObserver]. The important case is that a
 * connected-but-not-yet-validated network (a fresh reconnect, before the system's internet probe
 * finishes) counts as online, while a captive portal or a suspended link does not — the old rule
 * required NET_CAPABILITY_VALIDATED and so reported a false "offline" on every reconnect.
 */
@RunWith(AndroidJUnit4::class)
class ConnectivityObserverTest {

    private fun caps(vararg capabilities: Int): NetworkCapabilities {
        val caps = ShadowNetworkCapabilities.newInstance()
        val shadow = shadowOf(caps)
        // Start from a clean slate so only the capabilities under test are present.
        shadow.removeCapability(NET_CAPABILITY_NOT_SUSPENDED)
        shadow.removeCapability(NET_CAPABILITY_VALIDATED)
        capabilities.forEach { shadow.addCapability(it) }
        return caps
    }

    @Test
    fun connected_but_not_yet_validated_is_online() {
        // Reconnect lag: INTERNET is present, the link is live, but the system has not finished
        // validating internet. This must be treated as online, not a flash of "offline".
        assertTrue(caps(NET_CAPABILITY_INTERNET, NET_CAPABILITY_NOT_SUSPENDED).isUsableForServer())
    }

    @Test
    fun validated_network_is_online() {
        assertTrue(
            caps(NET_CAPABILITY_INTERNET, NET_CAPABILITY_NOT_SUSPENDED, NET_CAPABILITY_VALIDATED)
                .isUsableForServer()
        )
    }

    @Test
    fun captive_portal_is_offline() {
        // A sign-in wall is in the way: our requests cannot get through until the user clears it.
        assertFalse(
            caps(NET_CAPABILITY_INTERNET, NET_CAPABILITY_NOT_SUSPENDED, NET_CAPABILITY_CAPTIVE_PORTAL)
                .isUsableForServer()
        )
    }

    @Test
    fun suspended_link_is_offline() {
        // Data paused (e.g. a call on 2G): nothing will go out right now, even though validated.
        assertFalse(caps(NET_CAPABILITY_INTERNET, NET_CAPABILITY_VALIDATED).isUsableForServer())
    }

    @Test
    fun a_network_without_internet_is_offline() {
        assertFalse(caps(NET_CAPABILITY_NOT_SUSPENDED, NET_CAPABILITY_VALIDATED).isUsableForServer())
    }
}
