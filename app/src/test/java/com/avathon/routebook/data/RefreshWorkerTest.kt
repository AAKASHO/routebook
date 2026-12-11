package com.avathon.routebook.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker.Result
import androidx.work.testing.TestListenableWorkerBuilder
import com.avathon.routebook.FakeLastSyncStore
import com.avathon.routebook.FakeStopDao
import com.avathon.routebook.RecordingSyncScheduler
import com.avathon.routebook.TestRouteApi
import com.avathon.routebook.data.local.StopDao
import com.avathon.routebook.data.local.StopEntity
import com.avathon.routebook.data.repo.StopRepository
import com.avathon.routebook.data.sync.RefreshWorker
import com.avathon.routebook.data.sync.RouteWorkerFactory
import com.avathon.routebook.stopDto
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RefreshWorkerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun worker(dao: StopDao, api: TestRouteApi): RefreshWorker {
        val repo = StopRepository(dao, api, RecordingSyncScheduler(), FakeLastSyncStore())
        return TestListenableWorkerBuilder<RefreshWorker>(context)
            .setWorkerFactory(RouteWorkerFactory { repo })
            .build()
    }

    @Test
    fun stores_the_stops_and_succeeds() = runBlocking {
        val dao = FakeStopDao()
        val result = worker(dao, TestRouteApi(listOf(stopDto("stp_1", 1), stopDto("stp_2", 2)))).doWork()

        assertEquals(Result.success(), result)
        assertEquals(2, dao.count())
    }

    @Test
    fun asks_for_a_retry_when_the_fetch_fails() = runBlocking {
        val api = TestRouteApi().apply { failFetch = true }
        assertEquals(Result.retry(), worker(FakeStopDao(), api).doWork())
    }

    @Test
    fun never_fails_terminally_even_if_the_database_throws() = runBlocking {
        val brokenDao = object : StopDao by FakeStopDao() {
            override suspend fun insertAllIfAbsent(stops: List<StopEntity>): List<Long> = throw IllegalStateException("db is on fire")
        }
        val api = TestRouteApi(listOf(stopDto("stp_1", 1)))
        assertEquals(Result.retry(), worker(brokenDao, api).doWork())
    }
}
