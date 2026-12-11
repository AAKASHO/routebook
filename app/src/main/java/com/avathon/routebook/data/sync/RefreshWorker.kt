package com.avathon.routebook.data.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.avathon.routebook.data.repo.StopRepository
import kotlin.coroutines.cancellation.CancellationException

/**
 * Fetches today's stops in the background. It exists so the first load does not depend on the
 * screen being open: if the foreground fetch fails (offline, flaky server), this runs once a
 * network is available and retries with exponential backoff. The UI just observes the database,
 * so the list appears by itself when the worker succeeds.
 *
 * Never returns failure (terminal): every problem is a retry.
 */
class RefreshWorker(
    appContext: Context,
    params: WorkerParameters,
    private val repository: StopRepository,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = try {
        if (repository.refresh().isSuccess) Result.success() else Result.retry()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.retry()
    }
}
