package com.avathon.routebook.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker.Result
import androidx.work.testing.TestListenableWorkerBuilder
import com.avathon.routebook.ExplodingDao
import com.avathon.routebook.FakeLastSyncStore
import com.avathon.routebook.FakeStopDao
import com.avathon.routebook.RecordingSyncScheduler
import com.avathon.routebook.TestRouteApi
import com.avathon.routebook.data.local.StopDao
import com.avathon.routebook.data.repo.StopRepository
import com.avathon.routebook.data.sync.RouteWorkerFactory
import com.avathon.routebook.data.sync.SyncWorker
import com.avathon.routebook.domain.SyncState
import com.avathon.routebook.stopDto
import com.avathon.routebook.stopEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the real [SyncWorker] (built by the real [RouteWorkerFactory]) and checks its contract with WorkManager. */
@RunWith(AndroidJUnit4::class)
class SyncWorkerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun worker(dao: StopDao, api: TestRouteApi): SyncWorker {
        val repo = StopRepository(dao, api, RecordingSyncScheduler(), FakeLastSyncStore())
        return TestListenableWorkerBuilder<SyncWorker>(context)
            .setWorkerFactory(RouteWorkerFactory { repo })
            .build()
    }

    private fun seeded(): Pair<FakeStopDao, TestRouteApi> = runBlocking {
        val dao = FakeStopDao()
        val api = TestRouteApi(listOf(stopDto("stp_1", 1)))
        dao.insertIfAbsent(stopEntity("stp_1", 1))
        dao.recordLocalChange("stp_1", com.avathon.routebook.domain.StopStatus.DELIVERED, "Priya", null, null, "req-1", 5L)
        dao to api
    }

    @Test
    fun succeeds_when_everything_was_pushed() = runBlocking {
        val (dao, api) = seeded()

        val result = worker(dao, api).doWork()

        assertEquals(Result.success(), result)
        assertEquals(SyncState.SYNCED, dao.getStop("stp_1")!!.syncState)
    }

    @Test
    fun asks_for_a_retry_when_a_push_fails() = runBlocking {
        val (dao, api) = seeded()
        api.failUpdates = true

        val result = worker(dao, api).doWork()

        assertEquals(Result.retry(), result)
        assertEquals(SyncState.PENDING, dao.getStop("stp_1")!!.syncState)
    }

    @Test
    fun asks_for_a_retry_instead_of_failing_on_a_non_io_error() = runBlocking {
        val (dao, api) = seeded()
        api.poisonIds += "stp_1"

        assertEquals(Result.retry(), worker(dao, api).doWork())
    }

    @Test
    fun never_fails_terminally_even_if_the_database_throws() = runBlocking {
        // 'failure' is terminal in a WorkManager chain and would strand every queued change.
        assertEquals(Result.retry(), worker(ExplodingDao(), TestRouteApi()).doWork())
    }
}
