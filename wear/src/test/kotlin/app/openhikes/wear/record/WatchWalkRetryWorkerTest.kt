package app.openhikes.wear.record

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.BackoffPolicy
import androidx.work.Clock
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.RunnableScheduler
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.openhikes.core.model.WatchWalkBackgroundRetry
import app.openhikes.core.model.WatchWalkRetrySituation
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The retry as WorkManager runs it: the real WorkManager, on a clock the test moves, runs
 * [WatchWalkRetryWorker] when each attempt is due, by the request
 * [WorkManagerWatchWalkRetryScheduler] builds, with the attempt itself replaced.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class WatchWalkRetryWorkerTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val time = VirtualTime()
    private val scheduler = WorkManagerWatchWalkRetryScheduler(context)

    /** Each attempt run: its number, and the minute it ran. */
    private val attempts = mutableListOf<Pair<Int, Long>>()

    /**
     * Whether attempt n (counted across every schedule) asks for another: by default, as one whose
     * walk never gets through and has had four attempts by the fourth.
     */
    private var triesAgain: (Int) -> Boolean = {
        WatchWalkBackgroundRetry.triesAgain(
            WatchWalkRetrySituation.LEFT_UNSENT,
            attemptsLeft = it < WatchWalkBackgroundRetry.MAX_ATTEMPTS
        )
    }

    @Before
    fun setUp() {
        val configuration = Configuration.Builder()
            .setClock(time)
            .setRunnableScheduler(time)
            .setExecutor(SynchronousExecutor())
            .setTaskExecutor(SynchronousExecutor())
            .setWorkerCoroutineContext(UnconfinedTestDispatcher())
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters
                    ): ListenableWorker? = if (workerClassName == WatchWalkRetryWorker::class.java.name) {
                        WatchWalkRetryWorker(appContext, workerParameters) {
                            WatchWalkRetryAttempt {
                                val number = attempts.size + 1
                                attempts += number to time.now / MINUTE
                                triesAgain(number)
                            }
                        }
                    } else {
                        null
                    }
                }
            )
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            configuration,
            WorkManagerTestInitHelper.ExecutorsMode.USE_TIME_BASED_SCHEDULING
        )
    }

    @After
    fun tearDown() {
        WorkManagerTestInitHelper.closeWorkDatabase()
    }

    @Test
    fun theRequestWaitsForTheFirstDelayBacksOffByTheRetrysNumbersAndSparesALowBattery() {
        val request = WorkManagerWatchWalkRetryScheduler.buildWorkRequest()

        assertThat(request.workSpec.workerClassName).isEqualTo(WatchWalkRetryWorker::class.java.name)
        assertThat(request.workSpec.initialDelay).isEqualTo(WatchWalkBackgroundRetry.FIRST_DELAY_MILLIS)
        assertThat(request.workSpec.backoffPolicy).isEqualTo(BackoffPolicy.EXPONENTIAL)
        assertThat(request.workSpec.backoffDelayDuration).isEqualTo(WatchWalkBackgroundRetry.BACKOFF_MILLIS)
        assertThat(request.workSpec.constraints.requiresBatteryNotLow()).isTrue()
        // The link to the phone is not a network: no network constraint holds the retry back.
        assertThat(request.workSpec.constraints.requiredNetworkType).isEqualTo(NetworkType.NOT_REQUIRED)
        // An attempt reads what waits from the disk: the request carries nothing of a walk.
        assertThat(request.workSpec.input.keyValueMap).isEmpty()
    }

    @Test
    fun aRetryThatNeverGetsThroughRunsItsAttemptsAtFiveFifteenThirtyFiveAndSeventyFiveMinutesThenEnds() {
        scheduler.arm()

        runFor(minutes = 600)

        assertThat(attempts).containsExactly(1 to 5L, 2 to 15L, 3 to 35L, 4 to 75L).inOrder()
        assertThat(state()).isEqualTo(WorkInfo.State.SUCCEEDED)
    }

    @Test
    fun armingAgainStartsTheScheduleOverWhetherItWaitsOrHasEnded() {
        scheduler.arm()
        runFor(minutes = 3)
        scheduler.arm()
        runFor(minutes = 10)
        assertThat(attempts).containsExactly(1 to 8L)

        // Waiting for its second attempt, due at minute 18: armed again, it comes at 5 minutes.
        runFor(minutes = 2)
        scheduler.arm()
        runFor(minutes = 10)
        assertThat(attempts).containsExactly(1 to 8L, 2 to 20L).inOrder()

        triesAgain = { false }
        runFor(minutes = 60)
        assertThat(attempts).containsExactly(1 to 8L, 2 to 20L, 3 to 30L).inOrder()
        assertThat(state()).isEqualTo(WorkInfo.State.SUCCEEDED)

        scheduler.arm()
        runFor(minutes = 10)
        assertThat(attempts.last()).isEqualTo(4 to 90L)
    }

    @Test
    fun aRoundThatDeliveredEverythingLetsTheRetryGoBeforeItRuns() {
        scheduler.arm()
        runFor(minutes = 2)

        scheduler.disarm()
        runFor(minutes = 600)

        assertThat(attempts).isEmpty()
        assertThat(state()).isEqualTo(WorkInfo.State.CANCELLED)
    }

    @Test
    fun aLowBatteryHoldsAnAttemptBackWithoutSpendingIt() {
        scheduler.arm()

        runFor(minutes = 60, batteryLow = true)
        assertThat(attempts).isEmpty()
        assertThat(state()).isEqualTo(WorkInfo.State.ENQUEUED)

        // Its time passed while the battery was low: it runs as soon as the battery recovers.
        runFor(minutes = 1)
        assertThat(attempts).containsExactly(1 to 60L)
    }

    private fun workInfo(): WorkInfo? = WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork(WorkManagerWatchWalkRetryScheduler.UNIQUE_WORK_NAME)
        .get()
        .lastOrNull()

    private fun state(): WorkInfo.State? = workInfo()?.state

    /**
     * Moves the clock on [minutes], a minute at a time, running what comes due; the battery is not
     * low unless [batteryLow], and is said to be so again after each run, as the system would.
     */
    private fun runFor(minutes: Int, batteryLow: Boolean = false) {
        repeat(minutes) {
            if (!batteryLow) batteryIsNotLow()
            shadowOf(Looper.getMainLooper()).idle()
            time.advanceBy(MINUTE)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun batteryIsNotLow() {
        val info = workInfo() ?: return
        if (info.state == WorkInfo.State.ENQUEUED) {
            checkNotNull(WorkManagerTestInitHelper.getTestDriver(context)).setAllConstraintsMet(info.id)
        }
    }

    /** WorkManager's clock and delayed runs, both on time the test moves. */
    private class VirtualTime :
        Clock,
        RunnableScheduler {
        var now = 0L
            private set
        private val due = mutableListOf<Pair<Long, Runnable>>()

        override fun currentTimeMillis(): Long = now

        override fun scheduleWithDelay(delayInMillis: Long, runnable: Runnable) {
            due += now + delayInMillis to runnable
        }

        override fun cancel(runnable: Runnable) {
            due.removeAll { it.second === runnable }
        }

        /** Moves on [millis], running each delayed run at its own time. */
        fun advanceBy(millis: Long) {
            val target = now + millis
            while (true) {
                val next = due.filter { it.first <= target }.minByOrNull { it.first } ?: break
                due.remove(next)
                now = maxOf(now, next.first)
                next.second.run()
            }
            now = target
        }
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
