package com.avathon.routebook.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.avathon.routebook.data.repo.WorkManagerSyncScheduler
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tests the real scheduler against a real (test-driven) WorkManager.
 *
 * Constraints are never satisfied in this harness, which is exactly the "offline" situation:
 * work is queued and waits. That lets us observe how repeated requests are queued.
 */
@RunWith(AndroidJUnit4::class)
class WorkManagerSyncSchedulerTest {

    private lateinit var workManager: WorkManager
    private lateinit var scheduler: WorkManagerSyncScheduler

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context, Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
        workManager = WorkManager.getInstance(context)
        scheduler = WorkManagerSyncScheduler(workManager)
    }

    private fun queued() = workManager.getWorkInfosForUniqueWork(WorkManagerSyncScheduler.UNIQUE_NAME).get()

    @Test
    fun a_request_is_queued_with_a_network_constraint() {
        scheduler.requestSync()

        val infos = queued()
        assertEquals(1, infos.size)
        assertEquals(WorkInfo.State.ENQUEUED, infos.single().state)
        assertEquals(NetworkType.CONNECTED, infos.single().constraints.requiredNetworkType)
    }

    @Test
    fun a_request_made_while_one_is_already_queued_is_chained_not_dropped() {
        // Regression for the lost wake-up: with ExistingWorkPolicy.KEEP the second request would be
        // discarded, so a change made while a worker was running might never be synced.
        scheduler.requestSync()
        scheduler.requestSync()
        scheduler.requestSync()

        val infos = queued()
        assertEquals("every request gets a run of its own", 3, infos.size)
        assertEquals(1, infos.count { it.state == WorkInfo.State.ENQUEUED })
        assertEquals("the rest wait behind it", 2, infos.count { it.state == WorkInfo.State.BLOCKED })
    }

    @Test
    fun refresh_is_queued_with_a_network_constraint_and_not_duplicated() {
        scheduler.requestRefresh()
        scheduler.requestRefresh()
        scheduler.requestRefresh()

        val infos = workManager.getWorkInfosForUniqueWork(WorkManagerSyncScheduler.REFRESH_UNIQUE_NAME).get()
        assertEquals("KEEP: a refresh already queued makes more pointless", 1, infos.size)
        assertEquals(NetworkType.CONNECTED, infos.single().constraints.requiredNetworkType)
    }
}
