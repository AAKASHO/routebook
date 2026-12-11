package com.avathon.routebook

import android.app.Application
import androidx.work.Configuration
import com.avathon.routebook.data.sync.RouteWorkerFactory
import com.avathon.routebook.di.AppContainer
import kotlinx.coroutines.launch

class RouteBookApp : Application(), Configuration.Provider {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Make sure changes left over from a previous run (or a killed process) get synced.
        container.applicationScope.launch { container.repository.resumePendingSync() }
    }

    // Supplies our manual-DI worker factory so WorkManager can build SyncWorker.
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(RouteWorkerFactory { container.repository })
            .build()
}
