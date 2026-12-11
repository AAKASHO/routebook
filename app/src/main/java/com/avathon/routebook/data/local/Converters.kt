package com.avathon.routebook.data.local

import androidx.room.TypeConverter
import com.avathon.routebook.domain.FailureReason
import com.avathon.routebook.domain.StopStatus
import com.avathon.routebook.domain.SyncState

/** Stores the enums as their names so DAO queries can filter on readable strings. */
class Converters {
    @TypeConverter fun statusToString(v: StopStatus): String = v.name
    @TypeConverter fun stringToStatus(v: String): StopStatus = StopStatus.valueOf(v)

    @TypeConverter fun reasonToString(v: FailureReason?): String? = v?.name
    @TypeConverter fun stringToReason(v: String?): FailureReason? = v?.let { FailureReason.valueOf(it) }

    @TypeConverter fun syncToString(v: SyncState): String = v.name
    @TypeConverter fun stringToSync(v: String): SyncState = SyncState.valueOf(v)
}
