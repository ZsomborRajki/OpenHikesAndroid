package app.openhikes.widget

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.glance.Applier
import androidx.glance.BitmapImageProvider
import androidx.glance.Emittable
import androidx.glance.EmittableImage
import androidx.glance.EmittableWithChildren
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.LocalState
import androidx.glance.TintColorFilterParams
import androidx.glance.action.ActionModifier
import androidx.glance.appwidget.RemoteViewsRoot
import androidx.glance.appwidget.action.StartActivityIntentAction
import androidx.glance.appwidget.testing.unit.hasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasText
import androidx.glance.text.EmittableText
import androidx.glance.unit.ColorProvider
import androidx.glance.unit.ResourceColorProvider
import androidx.test.core.app.ApplicationProvider
import app.openhikes.MainActivity
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.model.TrailWidgetEntry
import app.openhikes.core.model.TrailWidgetPolicy
import app.openhikes.core.model.arrivalEpochMillis
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWidgetSnapshotStore
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Instant
import java.util.TimeZone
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
    fun arrivalRedrawReplacesTheEstimateWithDistanceInTextAndSpeech() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(TrailStatsGlanceWidget.MEDIUM_SIZE)
        val entry = TrailWidgetPreviewData.followedTrailEntry()
        val trail = checkNotNull(entry.trail)
        val close = trail.copy(walk = checkNotNull(trail.walk).copy(secondsLeft = 120.0))
        val redraw = entry.copy(trail = close, dateEpochMillis = checkNotNull(close.arrivalEpochMillis))
        provideComposable { StatsContent(redraw) }

        onNode(hasText("3.2 km left")).assertExists()
        onNode(hasText("8.4 km long")).assertExists()
        onNode(hasText("2m left")).assertDoesNotExist()
        onNode(hasContentDescription("3.2 kilometers left, 8.4 kilometers long")).assertExists()
        onNode(hasContentDescription("arrive about")).assertDoesNotExist()
    }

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
                "62 percent hiked, Toward the trail end, 95 meters still to climb, " +
                    "945 meters now · top 1,040 meters, 14 degrees Celsius"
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
    fun aPausedRecordingSaysSoOnceInItsHeadingOnTheMediumSize() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(TrailStatsGlanceWidget.MEDIUM_SIZE)
        provideComposable { StatsContent(TrailWidgetPreviewData.pausedRecordingEntry()) }

        // The heading says it, in place of a clock that would stand still through the pause; the
        // title over it names what is paused, and says it no second time.
        onNode(hasText("Hike Recording")).assertExists()
        onNode(hasText("Recording Paused")).assertDoesNotExist()
        onAllNodes(hasText("Paused", ignoreCase = true)).assertCountEquals(1)
        onNode(hasText("34m")).assertDoesNotExist()
        onNode(hasText("3.4 km · 4.9 km/h")).assertExists()
        onNode(hasContentDescription("Hike Recording, Paused, Started ", ignoreCase = false)).assertExists()
    }

    @Test
    fun aSeaLevelRouteShowsItsZeroHeights() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(TrailStatsGlanceWidget.MEDIUM_SIZE)
        val idle = TrailWidgetPreviewData.idleTrailEntry()
        val zeros = checkNotNull(idle.trail).copy(
            elevationLowMeters = 0.0,
            elevationHighMeters = 0.0,
            elevationGainMeters = 0.0,
            elevationLossMeters = 0.0,
            elevationProfileMeters = List(8) { 0.0 }
        )
        provideComposable { StatsContent(idle.copy(trail = zeros)) }

        onNode(hasText("8.4 km")).assertExists()
        onNode(hasText("Lowest 0 m · top 0 m")).assertExists()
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
        val store = FakeWidgetSnapshotStore()
        val selected = TrailWidgetPreviewData.followedTrailSnapshot
        val pinned = selected.copy(hikeId = HikeId("pinned-2"), title = "Summit Circuit", liveFix = null, walk = null)
        store.saveSelectedTrail(selected)
        store.savePinnedTrail(pinned)
        val prefsState = mutableStateOf<Preferences>(emptyPreferences())

        withLiveSession(store, prefsState, scheduleRedraw = {}) { root, pump ->
            assertThat(texts(root)).containsAtLeast("Pine Ridge Loop", "40m left")
            assertThat(deepLinks(root)).containsExactly(TrailWidgetDeepLink.hikeUri(selected.hikeId))

            prefsState.value = preferencesOf(TrailGlanceWidget.PINNED_HIKE_ID_KEY to pinned.hikeId.value)
            pump()
            assertThat(texts(root)).containsAtLeast("Summit Circuit", "8.4 km")
            assertThat(deepLinks(root)).containsExactly(TrailWidgetDeepLink.hikeUri(pinned.hikeId))

            store.saveRecording(TrailWidgetPreviewData.activeRecordingSnapshot)
            pump()
            assertThat(texts(root)).contains("Recording Hike")
            assertThat(texts(root)).doesNotContain("Summit Circuit")
            assertThat(deepLinks(root)).containsExactly(
                TrailWidgetDeepLink.uriFor(TrailWidgetDeepLink.Destination.Recording)
            )
        }
    }

    @Test
    fun theLiveSessionAsksToBeDrawnAgainWhenWhatItShowsChangesByItself() = runTest {
        val store = FakeWidgetSnapshotStore()
        val selected = TrailWidgetPreviewData.followedTrailSnapshot
        store.saveSelectedTrail(selected)
        val redrawsAsked = mutableListOf<Long>()

        val prefsState = mutableStateOf<Preferences>(emptyPreferences())

        withLiveSession(store, prefsState, scheduleRedraw = { redrawsAsked += it }) { root, pump ->
            // The panel's field and the bar's track are masks the launcher colors from the theme
            // as it draws them, so a switch to dark mode or a new wallpaper recolors them with no
            // redraw; nothing drawn takes a theme color in its pixels.
            val themeTints = tints(root).filterIsInstance<ResourceColorProvider>()
            assertThat(themeTints).hasSize(2)
            assertThat(themeTints).containsNoDuplicates()
            // The walk's figures change by themselves once it has not written for as long as a walk
            // under way never goes quiet, which comes before its arrival: a redraw is asked for then.
            assertThat(redrawsAsked.last())
                .isEqualTo(selected.updatedAtEpochMillis + TrailWidgetPolicy.WALK_LIVE_FOR_MILLIS)
            assertThat(redrawsAsked.last()).isLessThan(checkNotNull(selected.arrivalEpochMillis))

            store.saveRecording(TrailWidgetPreviewData.activeRecordingSnapshot)
            pump()
            assertThat(redrawsAsked.last())
                .isEqualTo(TrailWidgetPreviewData.PREVIEW_EPOCH_MILLIS + TrailWidgetPolicy.RECORDING_REFRESH_MILLIS)
        }
    }

    @Test
    fun twoMediumWidgetsSideBySideEachKeepTheHikeItIsPinnedTo() = runTest {
        val store = FakeWidgetSnapshotStore()
        val ridge = TrailWidgetPreviewData.followedTrailSnapshot.copy(liveFix = null, walk = null)
        val summit = ridge.copy(hikeId = HikeId("summit"), title = "Summit Circuit", totalDistanceMeters = 12_600.0)
        val lake = ridge.copy(hikeId = HikeId("lake"), title = "Lake Walk", totalDistanceMeters = 3_100.0)
        // The trail open in the app is a third hike, which neither pinned widget falls back to.
        store.saveSelectedTrail(lake)
        store.savePinnedTrail(ridge)
        store.savePinnedTrail(summit)
        // Each placed widget has a Glance state of its own, keyed by its app widget ID.
        val left = mutableStateOf(preferencesOf(TrailGlanceWidget.PINNED_HIKE_ID_KEY to ridge.hikeId.value))
        val right = mutableStateOf(preferencesOf(TrailGlanceWidget.PINNED_HIKE_ID_KEY to summit.hikeId.value))

        withLiveSession(store, left, scheduleRedraw = {}) { leftRoot, pumpLeft ->
            withLiveSession(store, right, scheduleRedraw = {}) { rightRoot, pumpRight ->
                val pumpBoth = {
                    pumpLeft()
                    pumpRight()
                }
                assertThat(texts(leftRoot)).containsAtLeast("Pine Ridge Loop", "8.4 km")
                assertThat(texts(rightRoot)).containsAtLeast("Summit Circuit", "12.6 km")
                assertThat(deepLinks(leftRoot)).containsExactly(TrailWidgetDeepLink.hikeUri(ridge.hikeId))
                assertThat(deepLinks(rightRoot)).containsExactly(TrailWidgetDeepLink.hikeUri(summit.hikeId))

                // One hike's route changes: its widget draws the change, and the other keeps its own.
                store.savePinnedTrail(summit.copy(title = "Summit Circuit North"))
                pumpBoth()
                assertThat(texts(leftRoot)).contains("Pine Ridge Loop")
                assertThat(texts(rightRoot)).contains("Summit Circuit North")

                // One widget is set to another hike; the one beside it is not.
                right.value = preferencesOf(TrailGlanceWidget.PINNED_HIKE_ID_KEY to lake.hikeId.value)
                store.savePinnedTrail(lake)
                pumpBoth()
                assertThat(texts(rightRoot)).containsAtLeast("Lake Walk", "3.1 km")
                assertThat(texts(leftRoot)).contains("Pine Ridge Loop")
                assertThat(texts(leftRoot)).doesNotContain("Lake Walk")
                assertThat(deepLinks(leftRoot)).containsExactly(TrailWidgetDeepLink.hikeUri(ridge.hikeId))
            }
        }
    }

    @Test
    fun aPausedRecordingsStartTimeFollowsAndroidsClockSettingAtTheNextRedraw() = runTest {
        val originalZone = TimeZone.getDefault()
        val original1224 = Settings.System.getString(context.contentResolver, Settings.System.TIME_12_24)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        try {
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
            val store = FakeWidgetSnapshotStore()
            // Paused, so no minute redraw would come: only the refresh the clock setting asks for.
            store.saveRecording(TrailWidgetPreviewData.pausedRecordingSnapshot)
            val refreshSignal = WidgetRefreshSignal()
            val prefsState = mutableStateOf<Preferences>(emptyPreferences())

            withLiveSession(store, prefsState, scheduleRedraw = {}, refreshSignal = refreshSignal) { root, pump ->
                // The recording's clock started 2,040 s before 2026-06-15 08:00 UTC: 07:26.
                assertThat(startedLine(root)).isEqualTo("Started 7:26 AM")

                Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
                refreshSignal.bump()
                pump()
                assertThat(startedLine(root)).isEqualTo("Started 07:26")
            }
        } finally {
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, original1224)
            TimeZone.setDefault(originalZone)
        }
    }

    @Test
    fun theStartTimeTalkBackHearsIsOnTheClockTheWidgetIsDrawnWith() = runGlanceAppWidgetUnitTest {
        val originalZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        try {
            setContext(context)
            setAppWidgetSize(TrailStatsGlanceWidget.MEDIUM_SIZE)
            provideComposable { StatsContent(TrailWidgetPreviewData.pausedRecordingEntry(), is24Hour = true) }

            onNode(hasContentDescription("Hike Recording, Paused, Started 07:26", ignoreCase = false)).assertExists()
            onNode(hasContentDescription("AM", ignoreCase = false)).assertDoesNotExist()
        } finally {
            TimeZone.setDefault(originalZone)
        }
    }

    @Test
    fun aSystemRegionChangeReachesBothWidgetsEvenWhenNoSessionIsRunning() {
        val receivers = context.packageManager.queryBroadcastReceivers(
            Intent(Intent.ACTION_LOCALE_CHANGED).setPackage(context.packageName),
            0
        )

        assertThat(receivers.map { it.activityInfo.name }).containsAtLeast(
            TrailGlanceWidgetReceiver::class.java.name,
            TrailStatsWidgetReceiver::class.java.name
        )
    }

    @Test
    fun androidsClockSettingAndTimeZoneBroadcastsReachTheTrailStatsWidget() {
        for (action in listOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)) {
            val receivers = context.packageManager.queryBroadcastReceivers(
                Intent(action).setPackage(context.packageName),
                0
            )

            assertWithMessage(action).that(receivers.map { it.activityInfo.name })
                .contains(TrailStatsWidgetReceiver::class.java.name)
        }
    }

    /** The recording's start line as drawn, with the narrow spaces some clocks use made plain. */
    private fun startedLine(root: Emittable): String? = texts(root)
        .map { it.replace('\u202F', ' ').replace('\u00A0', ' ') }
        .firstOrNull { it.startsWith("Started ") }

    /**
     * Runs a medium Trail Stats widget's live session on [store], pinned as [prefsState] says, drawn
     * once before [block].
     */
    private suspend fun TestScope.withLiveSession(
        store: FakeWidgetSnapshotStore,
        prefsState: MutableState<Preferences>,
        scheduleRedraw: (Long) -> Unit,
        refreshSignal: WidgetRefreshSignal = WidgetRefreshSignal(),
        block: suspend (root: RemoteViewsRoot, pump: () -> Unit) -> Unit
    ) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(Instant.ofEpochMilli(TrailWidgetPreviewData.PREVIEW_EPOCH_MILLIS))
        val settings = FakeUserSettingsRepository()
        val pin = prefsState.value[TrailGlanceWidget.PINNED_HIKE_ID_KEY]?.let(::HikeId)
        val initialLoaded = TrailGlanceWidget.loadWidgetData(pin, store, settings, clock, dispatcher)
        val initialKey = TrailGlanceWidget.WidgetLoadKey(pin, store.snapshotVersion.value, 0L)
        val frameClock = BroadcastFrameClock()
        val recomposer = Recomposer(dispatcher + frameClock)
        val root = RemoteViewsRoot(maxDepth = 50)
        val composition = Composition(Applier(root), recomposer)
        val recomposeJob = launch(dispatcher + frameClock) { recomposer.runRecomposeAndApplyChanges() }
        var frameNanos = 0L
        val pump = {
            repeat(4) {
                Snapshot.sendApplyNotifications()
                runCurrent()
                frameNanos += 16_000_000L
                frameClock.sendFrame(frameNanos)
                advanceUntilIdle()
            }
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
                        scheduleRedraw = scheduleRedraw,
                        content = TrailStatsDrawing
                    )
                }
            }
            pump()
            block(root, pump)
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposeJob.cancel()
        }
    }

    @androidx.compose.runtime.Composable
    private fun StatsContent(entry: TrailWidgetEntry, is24Hour: Boolean = false) {
        GlanceTheme {
            TrailStatsWidgetContent(entry = entry, units = RegionalUnits(), is24Hour = is24Hour)
        }
    }

    private fun texts(node: Emittable): List<String> = buildList {
        if (node is EmittableText) add(node.text)
        if (node is EmittableWithChildren) node.children.forEach { addAll(texts(it)) }
    }

    /** What each bitmap image is tinted with, where it is tinted. */
    private fun tints(node: Emittable): List<ColorProvider> = buildList {
        if (node is EmittableImage && node.provider is BitmapImageProvider) {
            (node.colorFilterParams as? TintColorFilterParams)?.colorProvider?.let(::add)
        }
        if (node is EmittableWithChildren) node.children.forEach { addAll(tints(it)) }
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
