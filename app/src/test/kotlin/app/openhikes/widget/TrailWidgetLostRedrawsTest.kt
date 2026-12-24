package app.openhikes.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeWidgetSnapshotStore
import app.openhikes.core.testing.android.FakeWidgetUpdateDispatcher
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class TrailWidgetLostRedrawsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val redraws = TrailWidgetRedrawScheduler(context, TestClock(Instant.ofEpochMilli(NOW)))
    private val updateDispatcher = FakeWidgetUpdateDispatcher(FakeWidgetSnapshotStore())

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
    }

    @Test
    fun aPlacedWidgetWithNoRedrawQueuedIsDrawnAgainAtTheStartOfTheApp() = runTest {
        placeWidget(TRAIL_WIDGET_ID, TrailGlanceWidgetReceiver::class.java)
        placeWidget(STATS_WIDGET_ID, TrailStatsWidgetReceiver::class.java)
        redraws.scheduleRedraw(TRAIL_WIDGET_ID, NOW + HOUR)

        startTheApp()
        assertThat(updateDispatcher.trailWidgetUpdateCount).isEqualTo(1)

        // Each drawing queues the next, so a start with nothing lost draws nothing.
        redraws.scheduleRedraw(STATS_WIDGET_ID, NOW + HOUR)
        startTheApp()
        assertThat(updateDispatcher.trailWidgetUpdateCount).isEqualTo(1)
    }

    @Test
    fun withNoWidgetPlacedNothingIsDrawn() = runTest {
        startTheApp()

        assertThat(updateDispatcher.trailWidgetUpdateCount).isEqualTo(0)
    }

    private fun TestScope.startTheApp() {
        TrailWidgetLostRedraws(
            context = context,
            redraws = redraws,
            updateDispatcher = updateDispatcher,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        ).start()
        runCurrent()
    }

    private fun placeWidget(appWidgetId: Int, receiver: Class<*>) {
        shadowOf(AppWidgetManager.getInstance(context)).addBoundWidget(
            appWidgetId,
            AppWidgetProviderInfo().apply { provider = ComponentName(context, receiver) }
        )
    }

    private companion object {
        const val NOW = 1_781_510_400_000L
        const val HOUR = 3_600_000L
        const val TRAIL_WIDGET_ID = 31
        const val STATS_WIDGET_ID = 32
    }
}
