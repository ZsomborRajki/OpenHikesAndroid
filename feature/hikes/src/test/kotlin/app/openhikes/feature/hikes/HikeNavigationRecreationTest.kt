package app.openhikes.feature.hikes

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.rememberNavBackStack
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeCommonsPhotoSearch
import app.openhikes.core.testing.android.FakeHikeLinkRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWatchTrailSender
import app.openhikes.core.ui.navigation.HikeDetailRoute as DetailKey
import app.openhikes.core.ui.navigation.LibraryTotalsRoute as TotalsKey
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.OpenHikesRoute
import app.openhikes.core.ui.navigation.WalkSummaryRoute
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HikeNavigationRecreationTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val gate = CompletableDeferred<Unit>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val navigators = mutableListOf<OpenHikesNavigator>()
    private lateinit var screen: @Composable (OpenHikesNavigator) -> Unit
    private lateinit var detail: HikeDetailViewModel
    private lateinit var list: HikeLibraryViewModel
    private lateinit var totals: LibraryTotalsViewModel

    private val hike = Hike(
        id = HikeId("h1"),
        title = "Thumsee Loop",
        distanceMeters = 1500.0,
        dateEpochMillis = 20_000L,
        route = listOf(RouteCoordinate(47.7180, 12.8300), RouteCoordinate(47.7200, 12.8320))
    )
    private val library = FakeHikeRepository(listOf(hike))
    private val walks = FakeTrailWalkController()

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun deletingFromDetailsStripsTheRestoredStack() {
        showDetail()
        library.deleteReply = gate
        composeRule.runOnIdle { detail.onConfirmDelete() }
        recreateAndFinish(DetailKey(hike.id), MapHomeRoute)
    }

    @Test
    fun deletingFromTheLibraryRemovesTheHikeOpenedWhileTheDeleteWasPending() {
        val row = runBlocking { library.hikes.first().single() }
        screen = { navigator ->
            list = viewModel { libraryViewModel() }
            HikeLibraryRoute(
                onOpenHike = { navigator.navigate(DetailKey(it)) },
                onHikeDeleted = navigator::removeRoutesForHike,
                viewModel = list,
                historyViewModel = viewModel {
                    LibraryHistoryViewModel(
                        library,
                        TestClock(),
                        { ZoneOffset.UTC },
                        Dispatchers.Main,
                        SavedStateHandle()
                    )
                }
            )
        }
        show()
        library.deleteReply = gate
        composeRule.runOnIdle {
            list.onRequestDelete(row)
            list.onConfirmDelete()
            navigators.last().navigate(DetailKey(hike.id))
        }
        recreateAndFinish(DetailKey(hike.id), MapHomeRoute)
    }

    @Test
    fun endingTheWalkOpensItsSummaryOnTheNewStack() {
        walks.emitStartNotice(hike.id, hike.title)
        val walkId = checkNotNull(walks.sessionState.value.walkId)
        walks.endWalkGate = gate
        showDetail()
        composeRule.runOnIdle {
            detail.onWalkAction(HikeWalkAction.ConfirmEndWalk) { _, _ -> error("Old activity") }
        }
        recreateAndFinish(DetailKey(hike.id), WalkSummaryRoute(hike.id, walkId))
    }

    @Test
    fun aManualEndBelongsToItsCallerEvenWhenTheSessionReachesDetailsFirst() {
        walks.emitStartNotice(hike.id, hike.title)
        val walkId = checkNotNull(walks.sessionState.value.walkId)
        showDetail()
        // The controller publishes the session before returning to the caller that owns navigation.
        // Leave that result unconsumed until details has seen the session.
        runBlocking { walks.endWalk() }
        composeRule.waitUntil(5_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            detail.uiState.value.walkSession.lastEndedWalk?.id == walkId ||
                navigators.last().currentRoute == WalkSummaryRoute(hike.id, walkId)
        }
        composeRule.runOnIdle {
            assertThat(navigators.last().currentRoute).isEqualTo(DetailKey(hike.id))
            detail.onConsumeEndedWalk("earlier-walk")
            assertThat(walks.sessionState.value.lastEndedWalk?.id).isEqualTo(walkId)
        }
    }

    @Test
    fun reachingTheEndOpensTheSummaryFromTheSession() {
        showDetail()
        val finished = HikeWalk(
            id = "finished",
            hikeId = hike.id,
            startedAtEpochMillis = 0L,
            endedAtEpochMillis = 600_000L,
            distanceMeters = hike.distanceMeters,
            durationSeconds = 600.0,
            endReason = TrailWalkEndReason.REACHED_END
        )
        walks.setSession(walks.sessionState.value.copy(lastEndedWalk = finished))
        awaitSummary(finished.id)
    }

    @Test
    fun aWalkEndedByARouteChangeStillOpensItsSummaryFromTheSession() {
        walks.emitStartNotice(hike.id, hike.title)
        val walkId = checkNotNull(walks.sessionState.value.walkId)
        showDetail()
        walks.onHikeRouteChanged(hike.id, emptyList())
        awaitSummary(walkId)
    }

    private fun awaitSummary(walkId: String) {
        composeRule.waitUntil(5_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            navigators.last().currentRoute == WalkSummaryRoute(hike.id, walkId)
        }
        assertThat(walks.sessionState.value.lastEndedWalk).isNull()
    }

    @Test
    fun totalsOpensTheRecordOnTheNewStack() {
        val delayed = object : HikeRepository by library {
            override fun observeHike(hikeId: HikeId) = library.observeHike(hikeId).onStart { gate.await() }
        }
        screen = { navigator ->
            totals = viewModel {
                LibraryTotalsViewModel(delayed, FakeUserSettingsRepository(), TestClock(), { ZoneOffset.UTC })
            }
            LibraryTotalsRoute(
                onBack = {},
                onOpenHike = { navigator.navigate(DetailKey(it)) },
                viewModel = totals
            )
        }
        show()
        composeRule.runOnIdle {
            navigators.last().navigate(TotalsKey)
            totals.onOpenRecordHike(hike.id)
        }
        recreateAndFinish(TotalsKey, DetailKey(hike.id))
    }

    private fun showDetail() {
        screen = { navigator ->
            detail = viewModel { detailViewModel() }
            HikeDetailRoute(
                hikeId = hike.id,
                onBack = {},
                onOpenRouteStyle = {},
                onOpenWalkSummary = { id, walk -> navigator.navigate(WalkSummaryRoute(id, walk)) },
                onHikeDeleted = navigator::removeRoutesForHike,
                onCollapseSheet = {},
                viewModel = detail
            )
        }
        show()
        composeRule.runOnIdle { navigators.last().navigate(DetailKey(hike.id)) }
    }

    private fun show() {
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val stack = rememberNavBackStack(MapHomeRoute)
                val navigator = remember { OpenHikesNavigator(stack).also(navigators::add) }
                OpenHikesTheme(dynamicColor = false) { screen(navigator) }
            }
        }
        composeRule.waitForIdle()
    }

    private fun recreateAndFinish(before: OpenHikesRoute, after: OpenHikesRoute) {
        composeRule.activityRule.scenario.recreate()
        show()
        assertThat(navigators).hasSize(2)
        assertThat(navigators.last().currentRoute).isEqualTo(before)
        gate.complete(Unit)
        composeRule.waitUntil(5_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            navigators.last().currentRoute == after
        }
        assertThat(navigators.first().currentRoute).isEqualTo(before)
    }

    private fun libraryViewModel() = HikeLibraryViewModel(
        hikeRepository = library,
        userSettingsRepository = FakeUserSettingsRepository(),
        recordingController = FakeRecordingController(),
        trailWalkController = walks,
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = RouteHighlightState(),
        mapFocusGate = MapFocusGate(),
        hikeLinks = FakeHikeLinkRepository(),
        importLandings = GpxImportLandings(),
        defaultDispatcher = Dispatchers.Main,
        savedState = SavedStateHandle()
    )

    private fun detailViewModel() = HikeDetailViewModel(
        savedState = SavedStateHandle(),
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = FakeAppReviewPrompt(),
        keptTileStore = FakeKeptTileStore(),
        hikeRepository = library,
        userSettingsRepository = FakeUserSettingsRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        trailWalkController = walks,
        recordingController = FakeRecordingController(),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = RouteHighlightState(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailPointSource = FakeTrailPointSource(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        routeElevationSource = FakeRouteElevationSource(isAvailable = false),
        hikeCommonsPhotoSearch = FakeHikeCommonsPhotoSearch(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        defaultDispatcher = Dispatchers.Main,
        applicationScope = scope,
        hikeLinks = FakeHikeLinkRepository(),
        watchTrailSender = FakeWatchTrailSender()
    )
}
