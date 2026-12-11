package com.avathon.routebook.data.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.avathon.routebook.data.repo.StopRepository
import kotlin.coroutines.cancellation.CancellationException

/**
 * Pushes pending changes to the server. WorkManager only runs it when the network constraint is
 * met, and retries with backoff when we return [Result.retry]. The repository reuses each row's
 * requestId, so a retried push is idempotent — nothing is applied twice.
 *
 * It never returns [Result.failure]: failure is terminal in a WorkManager chain, and a transient
 * problem must not strand the courier's queued changes. Anything unexpected becomes a retry.
 */
class SyncWorker(
    appContext: Context,
    params: WorkerParameters,
    private val repository: StopRepository,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = try {
        if (repository.syncPending()) Result.success() else Result.retry()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.retry()
    }
}
