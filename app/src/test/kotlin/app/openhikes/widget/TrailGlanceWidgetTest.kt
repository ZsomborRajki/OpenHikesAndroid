package app.openhikes.widget

import android.content.Context
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.TrailWidgetEntry
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailGlanceWidgetTest {
    @Test
    fun compactTrailRendersTemperatureTwoMetricsAndSpokenSummaryWithoutDuplicatingTitle() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext<Context>())
        setAppWidgetSize(TrailGlanceWidget.COMPACT_SIZE)
        provideComposable {
            GlanceTheme {
                TrailGlanceWidgetContent(
                    entry = TrailWidgetPreviewData.followedTrailEntry(),
                    distanceUnit = DistanceUnit.METRIC,
                    isDarkTheme = false
                )
            }
        }

        onNode(hasText("14°")).assertExists()
        onNode(hasText("420 m")).assertExists()
        onNode(hasText("8.4 km")).assertExists()
        // Compact size gives up the 3rd chip (current elevation 945 m) and bottom title line.
        onNode(hasText("945 m")).assertDoesNotExist()
        onNode(hasText("Pine Ridge Loop")).assertDoesNotExist()
        onNode(hasContentDescription("Pine Ridge Loop")).assertExists()
    }

    @Test
    fun mediumTrailShowsThirdElevationChipAndTrailTitle() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext<Context>())
        setAppWidgetSize(TrailGlanceWidget.MEDIUM_SIZE)
        provideComposable {
            GlanceTheme {
                TrailGlanceWidgetContent(
                    entry = TrailWidgetPreviewData.followedTrailEntry(),
                    distanceUnit = DistanceUnit.METRIC,
                    isDarkTheme = true
                )
            }
        }

        onNode(hasText("14°")).assertExists()
        onNode(hasText("420 m")).assertExists()
        onNode(hasText("8.4 km")).assertExists()
        onNode(hasText("945 m")).assertExists()
        onNode(hasText("Pine Ridge Loop")).assertExists()
    }

    @Test
    fun recordingStateShowsHikerWeatherRecordingChipsAndSpokenRecordingOrPausedStatus() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext<Context>())
        setAppWidgetSize(TrailGlanceWidget.MEDIUM_SIZE)
        provideComposable {
            GlanceTheme {
                TrailGlanceWidgetContent(
                    entry = TrailWidgetPreviewData.pausedRecordingEntry(),
                    distanceUnit = DistanceUnit.METRIC,
                    isDarkTheme = false
                )
            }
        }

        onNode(hasText("11°")).assertExists()
        onNode(hasText("240 m")).assertExists()
        onNode(hasText("3.4 km")).assertExists()
        onNode(hasContentDescription("Recording Paused")).assertExists()
    }

    @Test
    fun emptyStateShowsSelectTrailPrompt() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext<Context>())
        setAppWidgetSize(TrailGlanceWidget.COMPACT_SIZE)
        provideComposable {
            GlanceTheme {
                TrailGlanceWidgetContent(
                    entry = TrailWidgetPreviewData.emptyEntry(),
                    distanceUnit = DistanceUnit.METRIC,
                    isDarkTheme = false
                )
            }
        }
        onNode(hasText("Select a trail in OpenHikes")).assertExists()
    }

    @Test
    fun pinnedMissingStateShowsUnavailablePrompt() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext<Context>())
        setAppWidgetSize(TrailGlanceWidget.COMPACT_SIZE)
        provideComposable {
            GlanceTheme {
                TrailGlanceWidgetContent(
                    entry = TrailWidgetEntry(
                        dateEpochMillis = 1_781_510_400_000L,
                        trail = null,
                        recording = null,
                        weather = null,
                        isPinnedMissing = true
                    ),
                    distanceUnit = DistanceUnit.METRIC,
                    isDarkTheme = false
                )
            }
        }
        onNode(hasText("Trail unavailable — tap to open OpenHikes")).assertExists()
    }
}
