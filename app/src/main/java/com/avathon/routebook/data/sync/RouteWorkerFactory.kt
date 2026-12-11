package com.avathon.routebook.data.sync

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.avathon.routebook.data.repo.StopRepository

/**
 * Manual DI for the worker: supplies the [StopRepository] to [SyncWorker]. Registered on the
 * WorkManager Configuration in RouteBookApp so WorkManager can construct the worker.
 */
class RouteWorkerFactory(
    private val repositoryProvider: () -> StopRepository,
) : WorkerFactory() {

    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? = when (workerClassName) {
        SyncWorker::class.java.name ->
            SyncWorker(appContext, workerParameters, repositoryProvider())
        RefreshWorker::class.java.name ->
            RefreshWorker(appContext, workerParameters, repositoryProvider())
        else -> null
    }
}
