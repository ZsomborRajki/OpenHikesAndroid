package app.openhikes.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.glance.Applier
import androidx.glance.Emittable
import androidx.glance.EmittableWithChildren
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.LocalState
import androidx.glance.action.ActionModifier
import androidx.glance.appwidget.RemoteViewsRoot
import androidx.glance.appwidget.action.StartActivityIntentAction
import androidx.glance.appwidget.testing.unit.hasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasText
import androidx.glance.text.EmittableText
import androidx.test.core.app.ApplicationProvider
import app.openhikes.MainActivity
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.model.TrailWidgetEntry
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWidgetSnapshotStore
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailStatsGlanceWidgetTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun theMediumSizeLeadsAWalkWithItsTimeLeftBarAndTheClimbAhead() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(TrailStatsGlanceWidget.MEDIUM_SIZE)
        provideComposable { StatsContent(TrailWidgetPreviewData.followedTrailEntry()) }

        onNode(hasText("Pine Ridge Loop")).assertExists()
        onNode(hasText("40m left")).assertExists()
        onNode(hasText("3.2 km · arrive about")).assertExists()
        onNode(hasText("62%")).assertExists()
        onNode(hasText("95 m still to climb")).assertExists()
        onNode(hasText("14°")).assertExists()
        // The medium size has room for one line under its bar; the heights are the one it drops.
        onNode(hasText("945 m now · top 1,040 m")).assertDoesNotExist()
        // The grid is the large size's.
        onNode(hasText("Highest point")).assertDoesNotExist()
        onNode(
            hasContentDescription(
                "Pine Ridge Loop, 40 minutes left, 3.2 kilometers, arrive about",
                ignoreCase = false
            )
        ).assertExists()
        // TalkBack hears every line, the one the size dropped too.
        onNode(
            hasContentDescription(
                "62 percent hiked, 95 meters still to climb, 945 meters now · top 1,040 meters, 14 degrees Celsius"
            )
        ).assertExists()
    }

    @Test
    fun aTallerMediumWidgetKeepsBothLines() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(320.dp, 200.dp))
        provideComposable { StatsContent(TrailWidgetPreviewData.followedTrailEntry()) }

        onNode(hasText("95 m still to climb")).assertExists()
        onNode(hasText("945 m now · top 1,040 m")).assertExists()
    }

    @Test
    fun theLargeSizeDrawsTheGridInPlaceOfTheLines() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(TrailStatsGlanceWidget.LARGE_SIZE)
        provideComposable { StatsContent(TrailWidgetPreviewData.followedTrailEntry()) }

        onNode(hasText("40m left")).assertExists()
        onNode(hasText("Climb left")).assertExists()
        onNode(hasText("Highest point")).assertExists()
        onNode(hasText("1,040 m")).assertExists()
        onNode(hasText("Elapsed")).assertExists()
        onNode(hasText("1h 5m")).assertExists()
        onNode(hasText("Length")).assertExists()
        onNode(hasText("95 m still to climb")).assertDoesNotExist()
        onNode(hasContentDescription("Climb left 95 meters, Elevation 945 meters, Highest point 1,040 meters"))
            .assertExists()
    }

    @Test
    fun aTrailNobodyIsOnLeadsWithItsLengthClimbAndHeights() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(TrailStatsGlanceWidget.MEDIUM_SIZE)
        provideComposable { StatsContent(TrailWidgetPreviewData.idleTrailEntry()) }

        onNode(hasText("8.4 km")).assertExists()
        onNode(hasText("420 m")).assertExists()
        onNode(hasText("415 m")).assertExists()
        onNode(hasText("Lowest 620 m · top 1,040 m")).assertExists()
        onNode(hasText("62%")).assertDoesNotExist()
        onNode(hasContentDescription("Pine Ridge Loop, 8.4 kilometers long, Ascent 420 meters, Descent 415 meters"))
            .assertExists()
    }

    @Test
    fun aRecordingLeadsWithItsClockAndTheLargeSizeSetsItsFiguresLarger() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(TrailStatsGlanceWidget.LARGE_SIZE)
        provideComposable { StatsContent(TrailWidgetPreviewData.activeRecordingEntry()) }

        onNode(hasText("Recording Hike")).assertExists()
        onNode(hasText("34m")).assertExists()
        onNode(hasText("Started ")).assertExists()
        onNode(hasText("3.4 km")).assertExists()
        onNode(hasText("240 m")).assertExists()
        onNode(hasText("185")).assertExists()
        onNode(hasText("Track points")).assertExists()
        onNode(hasText("11°")).assertExists()
        onNode(hasContentDescription("Recording Hike, Elapsed 34 minutes, Started ")).assertExists()
    }

    @Test
    fun aPausedRecordingIsTitledSoOnTheMediumSize() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(TrailStatsGlanceWidget.MEDIUM_SIZE)
        provideComposable { StatsContent(TrailWidgetPreviewData.pausedRecordingEntry()) }

        onNode(hasText("Recording Paused")).assertExists()
        onNode(hasText("34m")).assertExists()
        onNode(hasText("3.4 km · 4.9 km/h")).assertExists()
    }

    @Test
    fun withNothingToShowItAsksForATrailAndAGonePinSaysSo() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(TrailStatsGlanceWidget.MEDIUM_SIZE)
        provideComposable {
            StatsContent(
                TrailWidgetEntry(
                    dateEpochMillis = TrailWidgetPreviewData.PREVIEW_EPOCH_MILLIS,
                    trail = null,
                    recording = null,
                    weather = null,
                    isPinnedMissing = true
                )
            )
        }

        onNode(hasText("Trail unavailable — tap to open OpenHikes")).assertExists()
    }

    @Test
    fun aTapOpensTheAppAndNeverActsOnARecording() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(TrailStatsGlanceWidget.MEDIUM_SIZE)
        provideComposable { StatsContent(TrailWidgetPreviewData.activeRecordingEntry()) }

        onNode(hasStartActivityClickAction(Intent(context, MainActivity::class.java))).assertExists()
    }

    @Test
    fun theLiveSessionShowsWhatTheTrailWidgetWouldAndARecordingOutranksAPin() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(Instant.ofEpochMilli(TrailWidgetPreviewData.PREVIEW_EPOCH_MILLIS))
        val store = FakeWidgetSnapshotStore()
        val settings = FakeUserSettingsRepository()
        val refreshSignal = WidgetRefreshSignal()
        val selected = TrailWidgetPreviewData.followedTrailSnapshot
        val pinned = selected.copy(hikeId = HikeId("pinned-2"), title = "Summit Circuit", liveFix = null, walk = null)
        store.saveSelectedTrail(selected)
        store.savePinnedTrail(pinned)
        val initialLoaded = TrailGlanceWidget.loadWidgetData(null, store, settings, clock, dispatcher)
        val initialKey = TrailGlanceWidget.WidgetLoadKey(null, store.snapshotVersion.value, 0L)
        val prefsState = mutableStateOf<Preferences>(emptyPreferences())
        val frameClock = BroadcastFrameClock()
        val recomposer = Recomposer(dispatcher + frameClock)
        val root = RemoteViewsRoot(maxDepth = 50)
        val composition = Composition(Applier(root), recomposer)
        val recomposeJob = launch(dispatcher + frameClock) { recomposer.runRecomposeAndApplyChanges() }
        var frameNanos = 0L
        fun pump(scope: TestScope) = repeat(4) {
            Snapshot.sendApplyNotifications()
            scope.runCurrent()
            frameNanos += 16_000_000L
            frameClock.sendFrame(frameNanos)
            scope.advanceUntilIdle()
        }
        try {
            composition.setContent {
                CompositionLocalProvider(
                    LocalContext provides context,
                    LocalSize provides TrailStatsGlanceWidget.MEDIUM_SIZE,
                    LocalState provides prefsState.value
                ) {
                    TrailGlanceLiveSession(
                        initialKey = initialKey,
                        initialLoaded = initialLoaded,
                        snapshotStore = store,
                        refreshSignal = refreshSignal,
                        settingsRepository = settings,
                        clock = clock,
                        ioDispatcher = dispatcher,
                        content = { entry, unit, isDarkTheme ->
                            TrailStatsWidgetContent(entry = entry, distanceUnit = unit, isDarkTheme = isDarkTheme)
                        }
                    )
                }
            }
            pump(this)
            assertThat(texts(root)).containsAtLeast("Pine Ridge Loop", "40m left")
            assertThat(deepLinks(root)).containsExactly(TrailWidgetDeepLink.hikeUri(selected.hikeId))

            prefsState.value = preferencesOf(TrailGlanceWidget.PINNED_HIKE_ID_KEY to pinned.hikeId.value)
            pump(this)
            assertThat(texts(root)).containsAtLeast("Summit Circuit", "8.4 km")
            assertThat(deepLinks(root)).containsExactly(TrailWidgetDeepLink.hikeUri(pinned.hikeId))

            store.saveRecording(TrailWidgetPreviewData.activeRecordingSnapshot)
            pump(this)
            assertThat(texts(root)).contains("Recording Hike")
            assertThat(texts(root)).doesNotContain("Summit Circuit")
            assertThat(deepLinks(root)).containsExactly(
                TrailWidgetDeepLink.uriFor(TrailWidgetDeepLink.Destination.Recording)
            )
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposeJob.cancel()
        }
    }

    @androidx.compose.runtime.Composable
    private fun StatsContent(entry: TrailWidgetEntry) {
        GlanceTheme {
            TrailStatsWidgetContent(entry = entry, distanceUnit = DistanceUnit.METRIC, isDarkTheme = false)
        }
    }

    private fun texts(node: Emittable): List<String> = buildList {
        if (node is EmittableText) add(node.text)
        if (node is EmittableWithChildren) node.children.forEach { addAll(texts(it)) }
    }

    /** The deep links the widget's tap targets open, read off their launch intents. */
    private fun deepLinks(node: Emittable): List<String> = buildList {
        node.modifier.foldIn(Unit) { _, element: GlanceModifier.Element ->
            val action = (element as? ActionModifier)?.action as? StartActivityIntentAction
            action?.intent?.getStringExtra(EXTRA_WIDGET_DEEP_LINK)?.let(::add)
        }
        if (node is EmittableWithChildren) node.children.forEach { addAll(deepLinks(it)) }
    }
}
