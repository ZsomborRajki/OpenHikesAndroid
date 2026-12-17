package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ShareCacheSweepWorkerTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        File(context.cacheDir, ShareFileStore.HIKES_DIR).deleteRecursively()
        File(context.cacheDir, ShareFileStore.PHOTOS_DIR).deleteRecursively()
    }

    @Test
    fun theSweepWaitsUntilTheNewestCopyHasExpired() {
        val request = WorkManagerShareCacheSweepScheduler.buildWorkRequest()

        assertThat(request.workSpec.initialDelay).isAtLeast(ShareFileStore.RETENTION_MILLIS)
        assertThat(request.workSpec.workerClassName).isEqualTo(ShareCacheSweepWorker::class.java.name)
        // Never wakes the phone for itself: it waits for an idle phone with battery to spare.
        assertThat(request.workSpec.constraints.requiresDeviceIdle()).isTrue()
        assertThat(request.workSpec.constraints.requiresBatteryNotLow()).isTrue()
    }

    @Test
    fun theWorkerRetiresExpiredCopiesOfHikesAndPhotosAndKeepsLiveOnes() = runTest {
        val clock = TestClock(SHARED_AT_MILLIS)
        val cache = ShareCache(context, clock, StandardTestDispatcher(testScheduler), sweepScheduler = {})
        val oldHike = cache.hikes.write("Old.gpx", "application/gpx+xml") { it.write(1) }.getOrThrow()
        val oldPhoto = cache.photos.write("Old.jpeg", "image/jpeg") { it.write(2) }.getOrThrow()
        clock.advanceBy(Duration.ofMillis(ShareFileStore.RETENTION_MILLIS))
        val livePhoto = cache.photos.write("Live.jpeg", "image/jpeg") { it.write(3) }.getOrThrow()

        val result = TestListenableWorkerBuilder<ShareCacheSweepWorker>(context)
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters
                    ): ListenableWorker = ShareCacheSweepWorker(appContext, workerParameters, cache)
                }
            )
            .build()
            .doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(oldHike.file.exists()).isFalse()
        assertThat(oldPhoto.file.exists()).isFalse()
        assertThat(livePhoto.file.isFile).isTrue()
    }

    private companion object {
        const val SHARED_AT_MILLIS = 1_780_000_000_000L
    }
}
