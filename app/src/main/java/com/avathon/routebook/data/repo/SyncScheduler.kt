package com.avathon.routebook.data.repo

import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.avathon.routebook.data.sync.RefreshWorker
import com.avathon.routebook.data.sync.SyncWorker
import java.util.concurrent.TimeUnit

/**
 * Abstraction over "please push pending changes". Kept as an interface so the repository
 * can be unit-tested on the JVM without a real WorkManager.
 */
interface SyncScheduler {
    fun requestSync()

    /** Please fetch today's stops in the background, retrying with backoff until it works. */
    fun requestRefresh()
}

/**
 * Real scheduler. Enqueues a network-constrained unique worker with exponential backoff.
 *
 * ExistingWorkPolicy.APPEND_OR_REPLACE, not KEEP. With KEEP, a request made while a worker is
 * already RUNNING is dropped; if that worker had already read its list of pending rows, the new
 * change would sit unsynced until something else happened to trigger a sync. APPEND_OR_REPLACE
 * chains the new request behind the running/queued one, so every change is guaranteed a run that
 * starts after it was written. While offline the chain simply waits on its network constraint;
 * each link drains ALL pending rows, so extra links finish instantly.
 */
class WorkManagerSyncScheduler(
    private val workManager: WorkManager,
) : SyncScheduler {

    override fun requestSync() {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .build()

        workManager.enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /**
     * Unlike pushes, a refresh is idempotent and "latest wins", so KEEP is right here: if one is
     * already queued or running, a second request adds nothing. It waits for a network, retries
     * with exponential backoff, and survives the app being closed.
     */
    override fun requestRefresh() {
        val request = OneTimeWorkRequestBuilder<RefreshWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .build()

        workManager.enqueueUniqueWork(REFRESH_UNIQUE_NAME, ExistingWorkPolicy.KEEP, request)
    }

    companion object {
        const val UNIQUE_NAME = "sync_stops"
        const val REFRESH_UNIQUE_NAME = "refresh_stops"
    }
}
