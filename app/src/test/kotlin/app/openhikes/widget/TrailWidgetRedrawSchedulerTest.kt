package app.openhikes.widget

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailWidgetRedrawSchedulerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val clock = TestClock(Instant.ofEpochMilli(NOW))
    private val scheduler = TrailWidgetRedrawScheduler(context, clock)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setMinimumLoggingLevel(Log.DEBUG)
                .setExecutor(SynchronousExecutor())
                .build()
        )
    }

    @Test
    fun eachWidgetWaitsForItsOwnEarliestMomentAndALaterOneLeavesItAlone() {
        scheduler.scheduleRedraw(STATS_WIDGET_ID, NOW + 15 * MINUTE)
        scheduler.scheduleRedraw(TRAIL_WIDGET_ID, NOW + 6 * 60 * MINUTE)
        val first = waiting(STATS_WIDGET_ID).single()

        // A later moment for the same widget: the earlier redraw comes first and asks again then.
        scheduler.scheduleRedraw(STATS_WIDGET_ID, NOW + 40 * MINUTE)
        assertThat(waiting(STATS_WIDGET_ID).single()).isEqualTo(first)

        // An earlier one takes its place.
        scheduler.scheduleRedraw(STATS_WIDGET_ID, NOW + 5 * MINUTE)
        val earlier = waiting(STATS_WIDGET_ID).single()
        assertThat(earlier).isNotEqualTo(first)
        assertThat(info(earlier).initialDelayMillis).isEqualTo(5 * MINUTE)

        // The other widget's redraw was never pushed back.
        assertThat(waiting(TRAIL_WIDGET_ID)).hasSize(1)
    }

    @Test
    fun aMomentAlreadyPassedIsAskedForAgainAndAWidgetTakenOffIsForgotten() {
        scheduler.scheduleRedraw(STATS_WIDGET_ID, NOW + MINUTE)
        val first = waiting(STATS_WIDGET_ID).single()

        // That redraw's moment has gone by; the next it asks for is later, and is waited for.
        clock.advanceBy(java.time.Duration.ofMinutes(2))
        scheduler.scheduleRedraw(STATS_WIDGET_ID, NOW + 20 * MINUTE)
        assertThat(waiting(STATS_WIDGET_ID).single()).isNotEqualTo(first)

        scheduler.cancel(intArrayOf(STATS_WIDGET_ID))
        assertThat(waiting(STATS_WIDGET_ID)).isEmpty()
    }

    /** As on a phone with no storage left: WorkManager takes the call, and its database refuses the write. */
    @Test
    fun aRedrawThatCouldNotBeQueuedIsAskedForAgainByTheNextDrawing() = runTest {
        val queue = WorkManagerImpl.getInstance(context).workDatabase.openHelper.writableDatabase
        queue.execSQL(
            "CREATE TRIGGER no_room BEFORE INSERT ON WorkSpec " +
                "BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END"
        )
        scheduler.scheduleRedraw(STATS_WIDGET_ID, NOW + 15 * MINUTE)
        assertThat(waiting(STATS_WIDGET_ID)).isEmpty()
        assertThat(scheduler.isRedrawQueued(STATS_WIDGET_ID)).isFalse()

        // Room again: the same moment, which is not taken for one already waiting.
        queue.execSQL("DROP TRIGGER no_room")
        scheduler.scheduleRedraw(STATS_WIDGET_ID, NOW + 15 * MINUTE)
        assertThat(waiting(STATS_WIDGET_ID)).hasSize(1)
        assertThat(scheduler.isRedrawQueued(STATS_WIDGET_ID)).isTrue()
    }

    private fun waiting(appWidgetId: Int): List<UUID> = WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork("openhikes_widget_redraw_$appWidgetId")
        .get()
        .filter { it.state == WorkInfo.State.ENQUEUED }
        .map { it.id }

    private fun info(id: UUID): WorkInfo = checkNotNull(WorkManager.getInstance(context).getWorkInfoById(id).get())

    private companion object {
        const val NOW = 1_781_510_400_000L
        const val MINUTE = 60_000L
        const val STATS_WIDGET_ID = 21
        const val TRAIL_WIDGET_ID = 22
    }
}
