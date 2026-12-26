package app.openhikes.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.children
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.glance.Applier
import androidx.glance.BitmapImageProvider
import androidx.glance.Emittable
import androidx.glance.EmittableImage
import androidx.glance.EmittableWithChildren
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.LocalState
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.glance.appwidget.RemoteViewsRoot
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.semantics.SemanticsModifier
import androidx.glance.semantics.SemanticsProperties
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasText
import androidx.glance.text.EmittableText
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.ArrivingTrail
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWidgetEntry
import app.openhikes.core.model.WalkShareMapLook
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherConditions
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.model.toSharedWeatherReading
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeTrailMapPictureRenderer
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWidgetSnapshotStore
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailGlanceWidgetTest {
    @Test
    fun compactTrailRendersTemperatureTwoMetricsAndSpokenSummaryWithoutDuplicatingTitle() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext<Context>())
        setAppWidgetSize(COMPACT_SIZE)
        provideComposable {
            GlanceTheme {
                TrailGlanceWidgetContent(
                    entry = TrailWidgetPreviewData.followedTrailEntry(),
                    units = RegionalUnits(),
                    is24Hour = true,
                    elapsedRealtimeMillis = ELAPSED_REALTIME_MILLIS
                )
            }
        }

        onNode(hasText("14°")).assertExists()
        onNode(hasText("420 m")).assertExists()
        onNode(hasText("8.4 km")).assertExists()
        // Compact size gives up the 3rd chip (current elevation 945 m).
        onNode(hasText("945 m")).assertDoesNotExist()
        onNode(hasText("Pine Ridge Loop")).assertDoesNotExist()
        onNode(hasContentDescription("Pine Ridge Loop")).assertExists()
        onNode(hasText("40m left")).assertExists()
    }

    @Test
    fun mediumTrailShowsThirdElevationChipTimeLeftAndArrivalButNotTheTitle() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext<Context>())
        setAppWidgetSize(MEDIUM_SIZE)
        provideComposable {
            GlanceTheme {
                TrailGlanceWidgetContent(
                    entry = TrailWidgetPreviewData.followedTrailEntry(),
                    units = RegionalUnits(),
                    is24Hour = true,
                    elapsedRealtimeMillis = ELAPSED_REALTIME_MILLIS
                )
            }
        }

        onNode(hasText("14°")).assertExists()
        onNode(hasText("420 m")).assertExists()
        onNode(hasText("8.4 km")).assertExists()
        onNode(hasText("945 m")).assertExists()
        onNode(hasText("Pine Ridge Loop")).assertDoesNotExist()
        onNode(hasText("40m left")).assertExists()
        onNode(hasText("arrive about")).assertExists()
        onNode(hasContentDescription("40 minutes left, arrive about")).assertExists()
    }

    @Test
    fun aTrailNobodyIsOnSaysNothingOnItsBottomLine() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext<Context>())
        setAppWidgetSize(MEDIUM_SIZE)
        provideComposable {
            GlanceTheme {
                TrailGlanceWidgetContent(
                    entry = TrailWidgetPreviewData.idleTrailEntry(),
                    units = RegionalUnits(),
                    is24Hour = true,
                    elapsedRealtimeMillis = ELAPSED_REALTIME_MILLIS
                )
            }
        }

        onNode(hasText("8.4 km")).assertExists()
        onNode(hasText("left")).assertDoesNotExist()
        onNode(hasText("arrive about")).assertDoesNotExist()
    }

    /** The bottom line is measured against the widget's width, which no fixed set of sizes tells. */
    @Test
    fun theWidgetIsDrawnToTheSizeItIsPlacedAt() {
        assertThat(TrailGlanceWidget().sizeMode).isEqualTo(SizeMode.Exact)
        assertThat(TrailGlanceWidget().previewSizeMode).isInstanceOf(SizeMode.Responsive::class.java)
    }

    /**
     * The launcher inflates the clock from the app's layout, and ticks it from the recording's start.
     * TalkBack can stop on it, and is told the time on it as it stands then.
     */
    @OptIn(ExperimentalGlanceRemoteViewsApi::class)
    @Test
    fun aRecordingsClockTicksFromItsStartThroughAPauseAndReadsItsTimeToTalkBack() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val elapsedRealtimeMillis = SystemClock.elapsedRealtime()
        for (entry in listOf(
            TrailWidgetPreviewData.activeRecordingEntry(),
            TrailWidgetPreviewData.pausedRecordingEntry()
        )) {
            val views = GlanceRemoteViews().compose(context, COMPACT_SIZE) {
                GlanceTheme {
                    TrailGlanceWidgetContent(
                        entry = entry,
                        units = RegionalUnits(),
                        is24Hour = true,
                        elapsedRealtimeMillis = elapsedRealtimeMillis
                    )
                }
            }.remoteViews.apply(context, FrameLayout(context))

            val clock = descendants(views).filterIsInstance<Chronometer>().single()
            assertThat(clock.base).isEqualTo(elapsedRealtimeMillis - 2_040_000L)
            assertThat(clock.text.toString()).isEqualTo("34:00")
            assertThat(clock.isImportantForAccessibility).isTrue()
            assertThat(clock.isScreenReaderFocusable).isTrue()
            assertThat(clock.contentDescription.toString()).isEqualTo("34 minutes, 0 seconds")
            assertThat(clock.accessibilityLiveRegion).isEqualTo(View.ACCESSIBILITY_LIVE_REGION_NONE)
            // The compact header has no room for the speed, so it stands beside the clock.
            assertThat(descendants(views).filterIsInstance<TextView>().map { it.text.toString() }).contains("4.9 km/h")
        }
    }

    @Test
    fun recordingStateShowsHikerWeatherRecordingChipsAndSpokenRecordingOrPausedStatus() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext<Context>())
        setAppWidgetSize(MEDIUM_SIZE)
        provideComposable {
            GlanceTheme {
                TrailGlanceWidgetContent(
                    entry = TrailWidgetPreviewData.pausedRecordingEntry(),
                    units = RegionalUnits(),
                    is24Hour = true,
                    elapsedRealtimeMillis = ELAPSED_REALTIME_MILLIS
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
        setAppWidgetSize(COMPACT_SIZE)
        provideComposable {
            GlanceTheme {
                TrailGlanceWidgetContent(
                    entry = TrailWidgetPreviewData.emptyEntry(),
                    units = RegionalUnits(),
                    is24Hour = true,
                    elapsedRealtimeMillis = ELAPSED_REALTIME_MILLIS
                )
            }
        }
        onNode(hasText("Select a trail in OpenHikes")).assertExists()
    }

    @Test
    fun pinnedMissingStateShowsUnavailablePrompt() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext<Context>())
        setAppWidgetSize(COMPACT_SIZE)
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
                    units = RegionalUnits(),
                    is24Hour = true,
                    elapsedRealtimeMillis = ELAPSED_REALTIME_MILLIS
                )
            }
        }
        onNode(hasText("Trail unavailable — tap to open OpenHikes")).assertExists()
    }

    @Test
    fun partialWeatherReadingWithoutSkyCodeStillPublishesValidTemperatureToWidget() = runGlanceAppWidgetUnitTest {
        val trail = checkNotNull(TrailWidgetPreviewData.followedTrailEntry().trail)
        val partialSnapshot = WeatherSnapshot(
            icon = null,
            temperatureCelsius = 12.4,
            conditionCode = null,
            isDaylight = null,
            capturedAtEpochMillis = TrailWidgetPreviewData.PREVIEW_EPOCH_MILLIS,
            conditions = WeatherConditions()
        )
        val widgetWeather = checkNotNull(
            WeatherBadgeState.Reading(
                snapshot = partialSnapshot,
                subject = WeatherSubject.Trail(
                    coordinate = trail.polyline.first(),
                    hikeId = trail.hikeId,
                    name = trail.title
                )
            ).toSharedWeatherReading()
        )

        setContext(ApplicationProvider.getApplicationContext<Context>())
        setAppWidgetSize(MEDIUM_SIZE)
        provideComposable {
            GlanceTheme {
                TrailGlanceWidgetContent(
                    entry = TrailWidgetEntry(
                        dateEpochMillis = TrailWidgetPreviewData.PREVIEW_EPOCH_MILLIS,
                        trail = trail,
                        recording = null,
                        weather = widgetWeather
                    ),
                    units = RegionalUnits(),
                    is24Hour = true,
                    elapsedRealtimeMillis = ELAPSED_REALTIME_MILLIS
                )
            }
        }

        onNode(hasText("12°")).assertExists()
        onNode(hasContentDescription("12 degrees Celsius")).assertExists()
    }

    @Test
    fun liveSessionReloadsOnPinSwitchRecordingTakeoverWeatherExpiryAndUnitChange() = runTest {
        val harness = createLiveSessionHarness(StandardTestDispatcher(testScheduler))
        try {
            harness.startAndPump(this)
            assertThat(collectTexts(harness.root)).containsAtLeast("14°", "8.4 km")
            assertThat(spoken(harness.root)).contains("Pine Ridge Loop")

            // 1. Switch pin in Preferences during the same active session.
            val pinnedIdValue = harness.pinnedTrail.hikeId.value
            harness.prefsState.value = preferencesOf(TrailGlanceWidget.PINNED_HIKE_ID_KEY to pinnedIdValue)
            harness.pump(this)
            assertThat(spoken(harness.root)).contains("Summit Circuit")
            assertThat(spoken(harness.root)).doesNotContain("Pine Ridge Loop")

            // 2. Start recording during the same active session -> takes over even pinned widget.
            harness.store.saveRecording(checkNotNull(TrailWidgetPreviewData.activeRecordingEntry().recording))
            harness.pump(this)
            assertThat(collectTexts(harness.root)).contains("3.4 km")
            assertThat(spoken(harness.root)).doesNotContain("Summit Circuit")

            // 3. Clear recording and unpin -> restores selected trail + weather.
            harness.store.clearRecording()
            harness.prefsState.value = emptyPreferences()
            harness.pump(this)
            assertThat(collectTexts(harness.root)).contains("14°")
            assertThat(spoken(harness.root)).contains("Pine Ridge Loop")

            // A region can pair miles with Celsius and change temperature independently.
            harness.settings.changeRegionalUnits(RegionalUnits(DistanceUnit.IMPERIAL, TemperatureUnit.CELSIUS))
            harness.pump(this)
            assertThat(collectTexts(harness.root)).containsAtLeast("5.2 mi", "14°")
            harness.settings.changeRegionalUnits(RegionalUnits(DistanceUnit.IMPERIAL, TemperatureUnit.FAHRENHEIT))
            harness.pump(this)
            assertThat(collectTexts(harness.root)).containsAtLeast("5.2 mi", "57°")

            // 4. Expire weather and bump refresh signal -> drops temperature without restarting session.
            harness.clock.advanceBy(Duration.ofMillis(SharedWeatherReading.MAXIMUM_AGE_MILLIS + 60_000L))
            harness.refreshSignal.bump()
            harness.pump(this)
            assertThat(spoken(harness.root)).contains("Pine Ridge Loop")
            assertThat(collectTexts(harness.root)).doesNotContain("57°")
        } finally {
            harness.dispose()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun thePlacedWidgetShowsTheMapUnderTheSelectedTrailAndThenTheRecording() = runTest {
        val harness = createLiveSessionHarness(StandardTestDispatcher(testScheduler))
        val renderer = harness.renderer
        renderer.drawsMaps = true
        try {
            harness.startAndPump(this)
            val trail = renderer.requests.single()
            assertThat(trail.look).isEqualTo(WalkShareMapLook.LIGHT)
            assertThat(trail.onDeviceOnly()).isFalse()
            assertThat(collectTexts(harness.root)).containsAtLeast("8.4 km", renderer.attribution.compactText)
            assertThat(Color.red(mapPixel(harness.root))).isGreaterThan(220)

            harness.refreshSignal.bump()
            harness.pump(this)
            assertThat(renderer.requests).hasSize(1)

            // Until a new camera answers, the red line stands on its own and has no credits.
            val gate = CompletableDeferred<Unit>()
            renderer.gate = gate
            harness.store.saveRecording(TrailWidgetPreviewData.activeRecordingSnapshot)
            harness.pump(this)
            assertThat(collectTexts(harness.root)).contains("3.4 km")
            assertThat(collectTexts(harness.root)).doesNotContain(renderer.attribution.compactText)
            assertThat(mapPixel(harness.root)).isEqualTo(Color.TRANSPARENT)
            assertThat(renderer.requests.last().view).isNotEqualTo(trail.view)

            gate.complete(Unit)
            harness.pump(this)
            assertThat(collectTexts(harness.root)).contains(renderer.attribution.compactText)
            assertThat(Color.red(mapPixel(harness.root))).isGreaterThan(220)
            val request = renderer.requests.last()
            val dot = request.view.project(TrailWidgetPreviewData.activeRecordingSnapshot.polyline.last())
            val bitmap = mapBitmap(harness.root)
            val x = (dot.x * bitmap.width / request.view.card.width).toInt()
            val y = (dot.y * bitmap.height / request.view.card.height).toInt()
            assertThat(bitmap.getPixel(x, y)).isEqualTo(TrailWidgetBitmapRenderer.RECORDING_TINT_ARGB)

            harness.store.clearRecording()
            harness.pump(this)
            assertThat(collectTexts(harness.root)).contains("8.4 km")
            assertThat(renderer.requests).hasSize(2)
        } finally {
            harness.dispose()
        }
    }

    @Test
    fun anAlreadyQueuedPictureTracksArrivalAndWalkRestrictions() = runTest {
        val harness = createLiveSessionHarness(StandardTestDispatcher(testScheduler))
        harness.renderer.neverAnswers = true
        try {
            harness.startAndPump(this)
            val pending = harness.renderer.requests.single()
            assertThat(pending.onDeviceOnly()).isFalse()
            val id = TrailWidgetPreviewData.followedTrailSnapshot.hikeId
            harness.walks.setSession(
                TrailWalkSessionState(arrivingTrail = ArrivingTrail(id, "Trail"), usesPhoneDataOnly = true)
            )
            assertThat(pending.onDeviceOnly()).isTrue()
            harness.walks.setSession(
                TrailWalkSessionState(walkedHikeId = id, phase = TrailWalkPhase.FOLLOWING, usesPhoneDataOnly = true)
            )
            assertThat(pending.onDeviceOnly()).isTrue()
            harness.walks.setSession(TrailWalkSessionState())
            assertThat(pending.onDeviceOnly()).isFalse()
        } finally {
            harness.dispose()
        }
    }

    @Test
    fun aTimedOutMapLeavesTheLineAndTheNextSnapshotCanRetryTheSameCamera() = runTest {
        val harness = createLiveSessionHarness(StandardTestDispatcher(testScheduler))
        val renderer = harness.renderer
        renderer.neverAnswers = true
        try {
            harness.startAndPump(this)
            advanceTimeBy(31_000L)
            harness.pump(this)
            assertThat(renderer.cancellations).isEqualTo(1)
            assertThat(collectTexts(harness.root)).contains("8.4 km")
            assertThat(collectTexts(harness.root)).doesNotContain(renderer.attribution.compactText)

            renderer.neverAnswers = false
            renderer.drawsMaps = true
            val trail = checkNotNull(harness.store.loadSelectedTrail())
            harness.store.saveSelectedTrail(trail.copy(updatedAtEpochMillis = trail.updatedAtEpochMillis + 1))
            harness.pump(this)
            assertThat(renderer.requests).hasSize(2)
            assertThat(renderer.requests.last()).isEqualTo(renderer.requests.first())
            assertThat(collectTexts(harness.root)).contains(renderer.attribution.compactText)
        } finally {
            harness.dispose()
        }
    }

    @Test
    @Config(qualifiers = "night")
    fun aBackgroundWalkStaysLocalAndAPendingDrawingIsCancelledWhenTheRecordingTakesOver() = runTest {
        val harness = createLiveSessionHarness(StandardTestDispatcher(testScheduler))
        harness.walks.setSession(
            TrailWalkSessionState(
                walkedHikeId = TrailWidgetPreviewData.followedTrailSnapshot.hikeId,
                phase = TrailWalkPhase.FOLLOWING,
                usesPhoneDataOnly = true
            )
        )
        harness.renderer.neverAnswers = true
        try {
            harness.startAndPump(this)
            val request = harness.renderer.requests.single()
            assertThat(request.onDeviceOnly()).isTrue()
            assertThat(request.look).isEqualTo(WalkShareMapLook.DARK)
            harness.store.saveRecording(TrailWidgetPreviewData.activeRecordingSnapshot.copy(polyline = emptyList()))
            harness.pump(this)
            assertThat(harness.renderer.cancellations).isEqualTo(1)
            assertThat(harness.renderer.requests).hasSize(1)
            assertThat(collectTexts(harness.root)).doesNotContain(harness.renderer.attribution.compactText)
        } finally {
            harness.dispose()
        }
    }

    private fun mapPixel(root: Emittable): Int = mapBitmap(root).let { it.getPixel(it.width / 6, it.height / 2) }

    private fun mapBitmap(root: Emittable): Bitmap = bitmaps(root).maxBy { it.width * it.height }

    private fun bitmaps(node: Emittable): List<Bitmap> = when (node) {
        is EmittableImage -> listOfNotNull((node.provider as? BitmapImageProvider)?.bitmap)
        is EmittableWithChildren -> node.children.flatMap(::bitmaps)
        else -> emptyList()
    }

    private suspend fun createLiveSessionHarness(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher
    ): LiveSessionHarness {
        val clock = TestClock(Instant.ofEpochMilli(TrailWidgetPreviewData.PREVIEW_EPOCH_MILLIS))
        val store = FakeWidgetSnapshotStore()
        val refreshSignal = WidgetRefreshSignal()
        val settings = FakeUserSettingsRepository()
        val selectedEntry = TrailWidgetPreviewData.followedTrailEntry()
        val selectedTrail = checkNotNull(selectedEntry.trail)
        val pinnedTrail = selectedTrail.copy(hikeId = HikeId("pinned-2"), title = "Summit Circuit")
        store.saveSelectedTrail(selectedTrail)
        store.savePinnedTrail(pinnedTrail)
        store.saveWeather(checkNotNull(selectedEntry.weather))
        val initialKey = TrailGlanceWidget.WidgetLoadKey(
            pinnedHikeId = null,
            snapshotVersion = store.snapshotVersion.value,
            refreshTick = refreshSignal.tick.value
        )
        val initialLoaded = TrailGlanceWidget.loadWidgetData(
            pinnedHikeId = null,
            snapshotStore = store,
            settingsRepository = settings,
            clock = clock,
            ioDispatcher = dispatcher
        )
        return LiveSessionHarness(
            dispatcher = dispatcher,
            clock = clock,
            store = store,
            refreshSignal = refreshSignal,
            settings = settings,
            pinnedTrail = pinnedTrail,
            initialKey = initialKey,
            initialLoaded = initialLoaded
        )
    }

    @Suppress("LongParameterList")
    private class LiveSessionHarness(
        private val dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        val clock: TestClock,
        val store: FakeWidgetSnapshotStore,
        val refreshSignal: WidgetRefreshSignal,
        val settings: FakeUserSettingsRepository,
        val pinnedTrail: app.openhikes.core.model.SharedTrailSnapshot,
        private val initialKey: TrailGlanceWidget.WidgetLoadKey,
        private val initialLoaded: TrailGlanceWidget.LoadedWidgetData
    ) {
        val prefsState = mutableStateOf<Preferences>(emptyPreferences())
        val renderer = FakeTrailMapPictureRenderer()
        val walks = FakeTrailWalkController()
        private val drawing = trailDrawing(TrailWidgetMaps(renderer, walks, dispatcher))
        private val frameClock = BroadcastFrameClock()
        private val recomposer = Recomposer(dispatcher + frameClock)
        val root = RemoteViewsRoot(maxDepth = 50)
        private val composition = Composition(Applier(root), recomposer)
        private var recomposeJob: kotlinx.coroutines.Job? = null
        private var frameNanos = 0L

        fun startAndPump(scope: kotlinx.coroutines.test.TestScope) {
            recomposeJob = scope.launch(dispatcher + frameClock) { recomposer.runRecomposeAndApplyChanges() }
            val context = ApplicationProvider.getApplicationContext<Context>()
            composition.setContent {
                CompositionLocalProvider(
                    LocalContext provides context,
                    LocalSize provides MEDIUM_SIZE,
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
                        content = drawing
                    )
                }
            }
            pump(scope)
        }

        fun pump(scope: kotlinx.coroutines.test.TestScope) {
            repeat(4) {
                Snapshot.sendApplyNotifications()
                scope.runCurrent()
                frameNanos += 16_000_000L
                frameClock.sendFrame(frameNanos)
                scope.runCurrent()
            }
        }

        fun dispose() {
            composition.dispose()
            recomposer.cancel()
            recomposeJob?.cancel()
        }
    }

    private fun descendants(view: View): List<View> =
        listOf(view) + (view as? ViewGroup)?.children?.flatMap(::descendants)?.toList().orEmpty()

    /** The widget's one spoken description. */
    private fun spoken(node: Emittable): String = descriptions(node).single()

    private fun descriptions(node: Emittable): List<String> {
        val own = node.modifier.foldIn(emptyList<String>()) { found, element ->
            if (element is SemanticsModifier) {
                found + element.configuration.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            } else {
                found
            }
        }
        return own + (node as? EmittableWithChildren)?.children?.flatMap(::descriptions).orEmpty()
    }

    private fun collectTexts(node: Emittable): List<String> {
        val result = ArrayList<String>()
        if (node is EmittableText) {
            result.add(node.text)
        }
        if (node is EmittableWithChildren) {
            for (child in node.children) {
                result.addAll(collectTexts(child))
            }
        }
        return result
    }

    private companion object {
        const val ELAPSED_REALTIME_MILLIS = 500_000L
    }
}

private val COMPACT_SIZE = DpSize(155.dp, 155.dp)
private val MEDIUM_SIZE = DpSize(300.dp, 155.dp)
