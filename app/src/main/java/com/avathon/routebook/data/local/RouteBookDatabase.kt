package com.avathon.routebook.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [StopEntity::class], version = 3, exportSchema = false)
@TypeConverters(Converters::class)
abstract class RouteBookDatabase : RoomDatabase() {
    abstract fun stopDao(): StopDao
}

/** Schema migrations. Pending offline changes live in this DB, so we never fall back to a wipe. */
object RouteBookMigrations {

    /** v2 adds [StopEntity.localRevision]; existing rows (including pending ones) start at 0. */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE stops ADD COLUMN localRevision INTEGER NOT NULL DEFAULT 0")
        }
    }

    /**
     * v3 splits the courier's failure note out of the shared [StopEntity.note] column into its own
     * [StopEntity.failureNote]. In the old schema, marking a stop failed with a note wrote that note
     * INTO `note`, overwriting the delivery instruction. So for exactly the rows that could have
     * happened to — FAILED with reason OTHER, the only case the old code wrote a note — the value now
     * in `note` is the failure note: move it across and clear the (already-lost) delivery note. Every
     * other row keeps its delivery note untouched. Pending rows migrate like any other and keep syncing.
     */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE stops ADD COLUMN failureNote TEXT DEFAULT NULL")
            db.execSQL(
                "UPDATE stops SET failureNote = note, note = NULL " +
                    "WHERE status = 'FAILED' AND failureReason = 'OTHER'"
            )
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3)
}
