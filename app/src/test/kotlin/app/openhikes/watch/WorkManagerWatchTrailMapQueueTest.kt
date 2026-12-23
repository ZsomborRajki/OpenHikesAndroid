package app.openhikes.watch

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchMapRequest
import app.openhikes.core.common.watch.WatchTrailMapCodec
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.WatchMapBlock
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailMapPictureRenderer
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The watch's asks as WorkManager holds and runs them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WorkManagerWatchTrailMapQueueTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val square = TileAddress(16, 34_312, 23_036)
    private val request = WatchTrailMapCodec.encodeRequest(WatchMapRequest("hike-1", WatchMapBlock(listOf(square))))

    @Test
    fun aNewAskTakesThePlaceOfThatWatchsLastAndStartsAtOnce() {
        // A worker that never ends, as a drawing under way.
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setMinimumLoggingLevel(Log.DEBUG)
                .setExecutor(SynchronousExecutor())
                .setTaskExecutor(SynchronousExecutor())
                .setWorkerFactory(NeverEndingWorkers)
                .build()
        )
        val queue = WorkManagerWatchTrailMapQueue(context)

        queue.enqueue("watch", request)
        val first = work().single()
        queue.enqueue("other watch", request)
        assertThat(work().single().state).isEqualTo(WorkInfo.State.RUNNING)
        assertThat(work("other watch").single().state).isEqualTo(WorkInfo.State.RUNNING)
        queue.enqueue("watch", request)

        assertThat(first.state).isEqualTo(WorkInfo.State.RUNNING)
        assertThat(work().filterNot { it.state.isFinished }.map { it.id }).doesNotContain(first.id)
        assertThat(work().filterNot { it.state.isFinished }).hasSize(1)
        assertThat(WorkManagerWatchTrailMapQueue.buildWorkRequest("watch", request).workSpec.expedited).isTrue()
    }

    @Test
    fun theWorkAnswersTheWatchWhoseRequestItCarries() = runTest {
        val link = FakeWearableMessageLink().apply {
            setNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, listOf("watch"))
        }
        val worker = worker(link, WorkManagerWatchTrailMapQueue.buildWorkRequest("watch", request).workSpec.input)

        assertThat(worker.doWork()).isEqualTo(ListenableWorker.Result.success())

        val sent = link.sentTo(WatchLinkPaths.TRAIL_MAP_PICTURE).single()
        assertThat(sent.nodeId).isEqualTo("watch")
        assertThat(WatchTrailMapCodec.decodePicture(sent.payload)?.square).isEqualTo(square)
    }

    private fun work(nodeId: String = "watch"): List<WorkInfo> = WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork(WorkManagerWatchTrailMapQueue.uniqueWorkName(nodeId)).get()

    private fun TestScope.worker(link: FakeWearableMessageLink, input: androidx.work.Data): WatchTrailMapWorker {
        val drawer = WatchTrailMapDrawer(
            link = link,
            hikeRepository = FakeHikeRepository(),
            renderer = FakeTrailMapPictureRenderer(),
            libraryStorage = LibraryStorage.Durable,
            defaultDispatcher = StandardTestDispatcher(testScheduler)
        )
        return TestListenableWorkerBuilder<WatchTrailMapWorker>(context)
            .setInputData(input)
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters
                    ): ListenableWorker = WatchTrailMapWorker(appContext, workerParameters, drawer)
                }
            )
            .build()
    }

    private object NeverEndingWorkers : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters
        ): ListenableWorker = object : ListenableWorker(appContext, workerParameters) {
            override fun startWork() = androidx.concurrent.futures.CallbackToFutureAdapter.getFuture<Result> { "never" }
        }
    }
}
