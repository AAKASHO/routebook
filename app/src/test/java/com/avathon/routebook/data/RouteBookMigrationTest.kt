package com.avathon.routebook.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avathon.routebook.data.local.RouteBookDatabase
import com.avathon.routebook.data.local.RouteBookMigrations
import com.avathon.routebook.domain.StopStatus
import com.avathon.routebook.domain.SyncState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A courier may have unsynced changes in a v1 database when the app updates. The migration must
 * keep them. This builds a genuine v1 database file, then opens it with the real v2 Room database
 * (which also validates the migrated schema against the entity).
 */
@RunWith(AndroidJUnit4::class)
class RouteBookMigrationTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dbName = "migration-test.db"

    private val v1Schema = """
        CREATE TABLE stops (
            id TEXT NOT NULL, sequence INTEGER NOT NULL, customerName TEXT NOT NULL,
            phone TEXT NOT NULL, addressLine TEXT NOT NULL, city TEXT NOT NULL,
            postcode TEXT NOT NULL, parcels INTEGER NOT NULL, note TEXT, status TEXT NOT NULL,
            recipientName TEXT, failureReason TEXT, serverUpdatedAt TEXT NOT NULL,
            syncState TEXT NOT NULL, pendingRequestId TEXT, clientUpdatedAt INTEGER,
            syncAttempts INTEGER NOT NULL, PRIMARY KEY(id))
    """.trimIndent()

    @Test
    fun migrating_v1_to_v2_keeps_unsynced_changes_and_starts_revisions_at_zero() {
        context.deleteDatabase(dbName)
        val file = context.getDatabasePath(dbName).also { it.parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { raw ->
            raw.execSQL(v1Schema)
            raw.execSQL(
                """INSERT INTO stops VALUES ('stp_1', 1, 'Meera', '+91 1', 'Addr', 'Blr', '560001',
                   2, NULL, 'DELIVERED', 'Priya', NULL, 't0', 'PENDING', 'req-old', 42, 2)"""
            )
            raw.version = 1
        }

        val db = Room.databaseBuilder(context, RouteBookDatabase::class.java, dbName)
            .addMigrations(*RouteBookMigrations.ALL)
            .allowMainThreadQueries()
            .build()
        try {
            val row = runBlocking { db.stopDao().getStop("stp_1") }!!
            assertEquals(StopStatus.DELIVERED, row.status)
            assertEquals("Priya", row.recipientName)
            assertEquals(SyncState.PENDING, row.syncState)
            assertEquals("req-old", row.pendingRequestId)
            assertEquals(2, row.syncAttempts)
            assertEquals(0, row.localRevision)

            // And the migrated pending row is a first-class citizen for the new guarded writes.
            val acked = runBlocking {
                db.stopDao().acknowledgePush("stp_1", 0, StopStatus.DELIVERED, "Priya", null, null, null, "t1")
            }
            assertEquals(1, acked)
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    /** v2 schema: v1 plus the localRevision column added by MIGRATION_1_2. */
    private val v2Schema = """
        CREATE TABLE stops (
            id TEXT NOT NULL, sequence INTEGER NOT NULL, customerName TEXT NOT NULL,
            phone TEXT NOT NULL, addressLine TEXT NOT NULL, city TEXT NOT NULL,
            postcode TEXT NOT NULL, parcels INTEGER NOT NULL, note TEXT, status TEXT NOT NULL,
            recipientName TEXT, failureReason TEXT, serverUpdatedAt TEXT NOT NULL,
            syncState TEXT NOT NULL, pendingRequestId TEXT, clientUpdatedAt INTEGER,
            syncAttempts INTEGER NOT NULL, localRevision INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(id))
    """.trimIndent()

    @Test
    fun migrating_v2_to_v3_moves_a_crammed_failure_note_and_keeps_real_delivery_notes() {
        context.deleteDatabase(dbName)
        val file = context.getDatabasePath(dbName).also { it.parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { raw ->
            raw.execSQL(v2Schema)
            // A FAILED/OTHER row: in v2 the courier's note was crammed into `note`, overwriting any
            // delivery instruction. v3 must move it into failureNote and clear note.
            raw.execSQL(
                """INSERT INTO stops VALUES ('stp_other', 1, 'Meera', '+91 1', 'Addr', 'Blr', '560001',
                   2, 'Gate locked', 'FAILED', NULL, 'OTHER', 't0', 'SYNCED', NULL, NULL, 0, 0)"""
            )
            // A FAILED/NOBODY_HOME row: its `note` is a genuine delivery instruction and must survive.
            raw.execSQL(
                """INSERT INTO stops VALUES ('stp_fixed', 2, 'Arjun', '+91 2', 'Addr', 'Blr', '560001',
                   1, 'Leave with security', 'FAILED', NULL, 'NOBODY_HOME', 't0', 'SYNCED', NULL, NULL, 0, 0)"""
            )
            raw.version = 2
        }

        val db = Room.databaseBuilder(context, RouteBookDatabase::class.java, dbName)
            .addMigrations(*RouteBookMigrations.ALL)
            .allowMainThreadQueries()
            .build()
        try {
            runBlocking {
                db.stopDao().getStop("stp_other")!!.let {
                    assertEquals(null, it.note)
                    assertEquals("Gate locked", it.failureNote)
                }
                db.stopDao().getStop("stp_fixed")!!.let {
                    assertEquals("Leave with security", it.note)
                    assertEquals(null, it.failureNote)
                }
            }
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }
}
