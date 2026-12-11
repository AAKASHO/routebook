package com.avathon.routebook.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Small abstraction for the "last synced" timestamp so the repository stays testable. */
interface LastSyncStore {
    val lastSynced: StateFlow<Long?>
    fun set(epochMillis: Long)
}

/** SharedPreferences-backed implementation; survives restarts. */
class SettingsStore(context: Context) : LastSyncStore {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _lastSynced = MutableStateFlow(prefs.getLong(KEY, 0L).takeIf { it > 0L })
    override val lastSynced: StateFlow<Long?> = _lastSynced

    override fun set(epochMillis: Long) {
        prefs.edit().putLong(KEY, epochMillis).apply()
        _lastSynced.value = epochMillis
    }

    private companion object {
        const val KEY = "last_synced_at"
    }
}
