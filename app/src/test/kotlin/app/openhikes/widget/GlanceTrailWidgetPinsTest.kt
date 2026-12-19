package app.openhikes.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.HikeId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GlanceTrailWidgetPinsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val pins = GlanceTrailWidgetPins(context)

    @Test
    fun aWidgetTheLauncherDoesNotKnowReportsFailureInsteadOfAPin() = runTest {
        assertThat(pins.loadPinnedHikeId(UNKNOWN_WIDGET_ID).isFailure).isTrue()
        assertThat(pins.savePinnedHikeId(UNKNOWN_WIDGET_ID, HikeId("lake-loop")).isFailure).isTrue()
        assertThat(pins.redraw(UNKNOWN_WIDGET_ID).isFailure).isTrue()
    }

    @Test
    fun aPinRoundTripsThroughGlanceStateAndClearsWhenFollowingTheSelectedTrail() = runTest {
        val providerInfo = AppWidgetProviderInfo().apply {
            provider = ComponentName(context, TrailGlanceWidgetReceiver::class.java)
        }
        shadowOf(AppWidgetManager.getInstance(context)).addBoundWidget(PLACED_WIDGET_ID, providerInfo)

        assertThat(pins.savePinnedHikeId(PLACED_WIDGET_ID, HikeId("lake-loop")).isSuccess).isTrue()
        assertThat(pins.loadPinnedHikeId(PLACED_WIDGET_ID).getOrThrow()).isEqualTo(HikeId("lake-loop"))

        assertThat(pins.savePinnedHikeId(PLACED_WIDGET_ID, hikeId = null).isSuccess).isTrue()
        assertThat(pins.loadPinnedHikeId(PLACED_WIDGET_ID).getOrThrow()).isNull()
    }

    @Test
    fun aTrailStatsWidgetKeepsItsPinTheSameWay() = runTest {
        val providerInfo = AppWidgetProviderInfo().apply {
            provider = ComponentName(context, TrailStatsWidgetReceiver::class.java)
        }
        shadowOf(AppWidgetManager.getInstance(context)).addBoundWidget(PLACED_STATS_WIDGET_ID, providerInfo)

        assertThat(pins.savePinnedHikeId(PLACED_STATS_WIDGET_ID, HikeId("ridge")).isSuccess).isTrue()
        assertThat(pins.loadPinnedHikeId(PLACED_STATS_WIDGET_ID).getOrThrow()).isEqualTo(HikeId("ridge"))
    }

    @Test
    fun eachWidgetIsRedrawnByItsOwnKindAndKeepsItsOwnPin() = runTest {
        val manager = shadowOf(AppWidgetManager.getInstance(context))
        manager.addBoundWidget(
            PLACED_WIDGET_ID,
            AppWidgetProviderInfo().apply { provider = ComponentName(context, TrailGlanceWidgetReceiver::class.java) }
        )
        manager.addBoundWidget(
            PLACED_STATS_WIDGET_ID,
            AppWidgetProviderInfo().apply { provider = ComponentName(context, TrailStatsWidgetReceiver::class.java) }
        )

        assertThat(pins.savePinnedHikeId(PLACED_WIDGET_ID, HikeId("lake-loop")).isSuccess).isTrue()
        assertThat(pins.savePinnedHikeId(PLACED_STATS_WIDGET_ID, HikeId("ridge")).isSuccess).isTrue()

        // A stats widget drawn by the Trail widget's class would take the other's layout.
        assertThat(pins.widgetFor(PLACED_STATS_WIDGET_ID)).isInstanceOf(TrailStatsGlanceWidget::class.java)
        assertThat(pins.widgetFor(PLACED_WIDGET_ID)).isInstanceOf(TrailGlanceWidget::class.java)
        assertThat(pins.loadPinnedHikeId(PLACED_WIDGET_ID).getOrThrow()).isEqualTo(HikeId("lake-loop"))
        assertThat(pins.loadPinnedHikeId(PLACED_STATS_WIDGET_ID).getOrThrow()).isEqualTo(HikeId("ridge"))
    }

    @Test
    fun twoTrailStatsWidgetsSideBySideKeepADifferentPinEach() = runTest {
        val manager = shadowOf(AppWidgetManager.getInstance(context))
        for (id in listOf(PLACED_STATS_WIDGET_ID, SECOND_STATS_WIDGET_ID)) {
            val info = AppWidgetProviderInfo().apply {
                provider = ComponentName(context, TrailStatsWidgetReceiver::class.java)
            }
            manager.addBoundWidget(id, info)
        }

        assertThat(pins.savePinnedHikeId(PLACED_STATS_WIDGET_ID, HikeId("ridge")).isSuccess).isTrue()
        assertThat(pins.savePinnedHikeId(SECOND_STATS_WIDGET_ID, HikeId("summit")).isSuccess).isTrue()
        assertThat(pins.loadPinnedHikeId(PLACED_STATS_WIDGET_ID).getOrThrow()).isEqualTo(HikeId("ridge"))
        assertThat(pins.loadPinnedHikeId(SECOND_STATS_WIDGET_ID).getOrThrow()).isEqualTo(HikeId("summit"))

        // Setting one up again, to follow the selected trail, leaves the other's pin where it was.
        assertThat(pins.savePinnedHikeId(SECOND_STATS_WIDGET_ID, hikeId = null).isSuccess).isTrue()
        assertThat(pins.loadPinnedHikeId(SECOND_STATS_WIDGET_ID).getOrThrow()).isNull()
        assertThat(pins.loadPinnedHikeId(PLACED_STATS_WIDGET_ID).getOrThrow()).isEqualTo(HikeId("ridge"))
        assertThat(pins.widgetFor(SECOND_STATS_WIDGET_ID)).isInstanceOf(TrailStatsGlanceWidget::class.java)
    }

    private companion object {
        const val UNKNOWN_WIDGET_ID = 4242
        const val PLACED_WIDGET_ID = 7
        const val PLACED_STATS_WIDGET_ID = 8
        const val SECOND_STATS_WIDGET_ID = 9
    }
}
