package app.openhikes.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeWidgetSnapshotStore
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GlanceWidgetUpdateDispatcherTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun everyTrailWidgetIsRedrawnOfBothKindsAndOneThatFailsDoesNotKeepTheOtherFromIt() = runTest {
        val attempted = mutableListOf<GlanceAppWidget>()

        updateEveryTrailWidget(context) { widget ->
            attempted += widget
            if (widget is TrailGlanceWidget) error("The launcher refused this one")
        }

        assertThat(attempted.map { it::class }).containsExactly(
            TrailGlanceWidget::class,
            TrailStatsGlanceWidget::class
        ).inOrder()
    }

    @Test
    fun theRecordingsClockRedrawsOnlyWhereATrailStatsWidgetIsPlaced() = runTest {
        val refreshSignal = WidgetRefreshSignal()
        val dispatcher = dispatcher(refreshSignal)

        // Only a Trail widget, which shows no clock: nothing is drawn again.
        placeWidget(TRAIL_WIDGET_ID, TrailGlanceWidgetReceiver::class.java)
        dispatcher.requestRecordingClockRedraw()
        runCurrent()
        assertThat(refreshSignal.tick.value).isEqualTo(0L)

        placeWidget(STATS_WIDGET_ID, TrailStatsWidgetReceiver::class.java)
        dispatcher.requestRecordingClockRedraw()
        runCurrent()
        assertThat(refreshSignal.tick.value).isEqualTo(1L)
    }

    private fun TestScope.dispatcher(refreshSignal: WidgetRefreshSignal): GlanceWidgetUpdateDispatcher {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        return GlanceWidgetUpdateDispatcher(
            context = context,
            snapshotStore = FakeWidgetSnapshotStore(),
            refreshSignal = refreshSignal,
            clock = TestClock(Instant.ofEpochMilli(1_781_510_400_000L)),
            ioDispatcher = testDispatcher,
            applicationScope = backgroundScope
        )
    }

    private fun placeWidget(appWidgetId: Int, receiver: Class<*>) {
        shadowOf(AppWidgetManager.getInstance(context)).addBoundWidget(
            appWidgetId,
            AppWidgetProviderInfo().apply { provider = ComponentName(context, receiver) }
        )
    }

    private companion object {
        const val TRAIL_WIDGET_ID = 11
        const val STATS_WIDGET_ID = 12
    }
}
