package com.avathon.routebook.di

import android.app.Application
import android.net.ConnectivityManager
import androidx.room.Room
import androidx.work.WorkManager
import com.avathon.routebook.data.SettingsStore
import com.avathon.routebook.data.local.RouteBookDatabase
import com.avathon.routebook.data.local.RouteBookMigrations
import com.avathon.routebook.data.remote.FakeRouteApi
import com.avathon.routebook.data.remote.RouteApi
import com.avathon.routebook.data.repo.StopRepository
import com.avathon.routebook.data.repo.WorkManagerSyncScheduler
import com.avathon.routebook.util.ConnectivityObserver
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Hand-rolled dependency container. The brief doesn't ask for a DI framework and there's a single
 * module, so manual DI keeps the graph obvious and easy to explain (see README). Everything here
 * is an app-lifetime singleton.
 */
class AppContainer(app: Application) {

    private val database = Room.databaseBuilder(
        app, RouteBookDatabase::class.java, "routebook.db"
    ).addMigrations(*RouteBookMigrations.ALL).build()

    val dao = database.stopDao()

    /** App-lifetime scope for fire-and-forget work that is not tied to any screen. */
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val connectivity = ConnectivityObserver(
        app.getSystemService(ConnectivityManager::class.java)
    )

    // The fake server persists to its OWN json file in filesDir, never the Room DB.
    private val api: RouteApi = FakeRouteApi(
        file = File(app.filesDir, "fake_server.json"),
        isOnline = connectivity::isOnline,
    )

    private val settings = SettingsStore(app)

    private val workManager = WorkManager.getInstance(app)

    val repository = StopRepository(
        dao = dao,
        api = api,
        scheduler = WorkManagerSyncScheduler(workManager),
        lastSyncStore = settings,
    )
}
