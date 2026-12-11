package com.avathon.routebook.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [StopEntity::class], version = 2, exportSchema = false)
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

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2)
}
