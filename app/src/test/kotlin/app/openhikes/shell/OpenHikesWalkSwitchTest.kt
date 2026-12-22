package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass
import app.openhikes.JOURNEY_WAIT_MILLIS
import app.openhikes.core.common.DefaultOpenHikesDispatchers
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkEnd
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import app.openhikes.core.ui.navigation.EntryProviderInstaller
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.hikes.HikeLibraryScreen
import app.openhikes.feature.hikes.HikeLibraryUiState
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class OpenHikesWalkSwitchTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val trailA = HikeId("ridge-loop")

    @Test
    fun endHikeAndRecordSurvivesRotationHandlesRefusalAndRetriesToRecording() {
        val walkController = FakeTrailWalkController()
        val recordingController = FakeRecordingController()
        val harness = launchShell(walkController, recordingController)

        walkController.emitStartNotice(trailA, "Ridge Loop")
        walkController.dismissStartNotice()

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_RECORDING_CONFIRM_DIALOG))
        composeRule.onNodeWithText("Ridge Loop", substring = true).assertIsDisplayed()

        // Rotate to landscape while confirmation dialog is open.
        harness.rotateToLandscape()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL))
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_RECORDING_CONFIRM_DIALOG).assertIsDisplayed()

        // Storage refuses on confirm -> refusal dialog offers Try Again / Keep Following across rotation.
        walkController.nextEndResult = TrailWalkEnd.Refused
        val refusedGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = refusedGate
        composeRule.onNodeWithText("End Hike and Record").performClick()
        composeRule.waitForIdle()
        refusedGate.complete(Unit)

        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_RECORDING_REFUSED_DIALOG))
        composeRule.onNodeWithText("Could not end this hike").assertIsDisplayed()
        assertThat(walkController.sessionState.value.isWalkActive).isTrue()
        assertThat(harness.autoStartCount).isEqualTo(0)

        harness.rotateToPortrait()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SHEET))
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_RECORDING_REFUSED_DIALOG).assertIsDisplayed()

        // Retry succeeds and transitions to recording once.
        val retryGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = retryGate
        composeRule.onNodeWithText("Try Again").performClick()
        composeRule.waitForIdle()
        retryGate.complete(Unit)

        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN))
        assertThat(walkController.sessionState.value.isWalkActive).isFalse()
        assertThat(harness.autoStartCount).isEqualTo(1)
    }

    /** As when the app is opened again while its process went on following the walk. */
    @Test
    fun whileALaunchLooksForARecordingTheWalkKeepsItsCapsuleAndRecordAsksToEndIt() {
        val walkController = FakeTrailWalkController()
        val recordingController = FakeRecordingController()
        launchShell(walkController, recordingController)
        walkController.emitStartNotice(trailA, "Ridge Loop")
        walkController.dismissStartNotice()

        recordingController.setSessionState(RecordingSessionState(phase = RecordingPhase.RECOVERING))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_RECORDING_CONFIRM_DIALOG))
    }

    @Test
    fun recordInsteadSurvivesRotationHandlesRefusalAndRetriesToRecording() {
        val walkController = FakeTrailWalkController()
        val recordingController = FakeRecordingController()
        val harness = launchShell(walkController, recordingController)

        runBlocking { walkController.startByHand(trailA) }
        walkController.emitOffTrailQuestion(trailA, "Ridge Loop")

        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_OFF_TRAIL_DIALOG))
        composeRule.onNodeWithText("Ridge Loop", substring = true).assertIsDisplayed()

        harness.rotateToLandscape()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL))
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_OFF_TRAIL_DIALOG).assertIsDisplayed()

        walkController.nextEndResult = TrailWalkEnd.Refused
        val refusedGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = refusedGate
        composeRule.onNodeWithText("Record Instead").performClick()
        composeRule.waitForIdle()
        refusedGate.complete(Unit)

        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_OFF_TRAIL_DIALOG))
        composeRule.onNodeWithText("Try Again").assertIsDisplayed()
        composeRule.onNodeWithText("Keep Following").assertIsDisplayed()
        assertThat(walkController.sessionState.value.isWalkActive).isTrue()
        assertThat(harness.autoStartCount).isEqualTo(0)

        harness.rotateToPortrait()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SHEET))
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_OFF_TRAIL_DIALOG).assertIsDisplayed()

        val retryGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = retryGate
        composeRule.onNodeWithText("Try Again").performClick()
        composeRule.waitForIdle()
        retryGate.complete(Unit)

        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN))
        assertThat(walkController.sessionState.value.isWalkActive).isFalse()
        assertThat(harness.autoStartCount).isEqualTo(1)
    }

    @Test
    fun gatedSameTrailReplacementAcrossRotationKeepsNewWalkForBothEntryPoints() {
        val walkController = FakeTrailWalkController()
        val recordingController = FakeRecordingController()
        val harness = launchShell(walkController, recordingController)

        // Entry point 1: End Hike and Record.
        walkController.emitStartNotice(trailA, "Ridge Loop")
        walkController.dismissStartNotice()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_RECORDING_CONFIRM_DIALOG))

        val endGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = endGate
        composeRule.onNodeWithText("End Hike and Record").performClick()
        composeRule.waitForIdle()

        harness.rotateToLandscape()
        runBlocking {
            walkController.endWalkGate = null
            walkController.endWalk()
            walkController.startByHand(trailA)
        }
        val secondWalkKey = checkNotNull(walkController.sessionState.value.activeWalkKey)
        endGate.complete(Unit)
        composeRule.waitForIdle()

        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(secondWalkKey)
        assertThat(harness.autoStartCount).isEqualTo(0)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertDoesNotExist()

        // Entry point 2: Record Instead on the replacement walk, then replaced again by walk 3.
        walkController.emitOffTrailQuestion(trailA, "Ridge Loop")
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_OFF_TRAIL_DIALOG))

        val offTrailGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = offTrailGate
        composeRule.onNodeWithText("Record Instead").performClick()
        composeRule.waitForIdle()

        harness.rotateToPortrait()
        runBlocking {
            walkController.endWalkGate = null
            walkController.endWalk()
            walkController.startByHand(trailA)
        }
        val thirdWalkKey = checkNotNull(walkController.sessionState.value.activeWalkKey)
        offTrailGate.complete(Unit)
        composeRule.waitForIdle()

        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(thirdWalkKey)
        assertThat(harness.autoStartCount).isEqualTo(0)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertDoesNotExist()
    }

    @Test
    fun keepFollowingDismissesRefusalWithoutEndingWalkForBothEntryPoints() {
        val walkController = FakeTrailWalkController()
        val recordingController = FakeRecordingController()
        val harness = launchShell(walkController, recordingController)

        walkController.emitStartNotice(trailA, "Ridge Loop")
        walkController.dismissStartNotice()
        val walkKey = checkNotNull(walkController.sessionState.value.activeWalkKey)

        walkController.nextEndResult = TrailWalkEnd.Refused
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_RECORDING_CONFIRM_DIALOG))
        composeRule.onNodeWithText("End Hike and Record").performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_RECORDING_REFUSED_DIALOG))
        composeRule.onNodeWithText("Keep Following").performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.WALK_RECORDING_REFUSED_DIALOG))

        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(walkKey)
        assertThat(harness.autoStartCount).isEqualTo(0)

        walkController.emitOffTrailQuestion(trailA, "Ridge Loop")
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_OFF_TRAIL_DIALOG))
        walkController.nextEndResult = TrailWalkEnd.Refused
        composeRule.onNodeWithText("Record Instead").performClick()
        composeRule.waitUntil(JOURNEY_WAIT_MILLIS) {
            composeRule.onAllNodes(hasText("Try Again")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Keep Following").performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.WALK_OFF_TRAIL_DIALOG))

        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(walkKey)
        assertThat(harness.autoStartCount).isEqualTo(0)
    }

    private class ShellHarness(private val setWindowSize: (WindowSizeClass) -> Unit, var autoStartCount: Int = 0) {
        fun rotateToLandscape() = setWindowSize(
            WindowSizeClass.BREAKPOINTS_V2.computeWindowSizeClass(800f, 400f)
        )

        fun rotateToPortrait() = setWindowSize(
            WindowSizeClass.BREAKPOINTS_V2.computeWindowSizeClass(411f, 891f)
        )
    }

    private fun launchShell(
        walkController: FakeTrailWalkController,
        recordingController: FakeRecordingController
    ): ShellHarness {
        val launchConfig = LaunchConfig(isUiTesting = true, simulatesOffline = true)
        val shellViewModel = createShellViewModel(walkController, recordingController, launchConfig)
        val recordingInstaller: EntryProviderInstaller = {
            entry<RecordingRoute> {
                Box(modifier = Modifier.testTag(OpenHikesTestTags.RECORDING_SCREEN))
            }
        }
        var windowSizeClass by mutableStateOf(
            WindowSizeClass.BREAKPOINTS_V2.computeWindowSizeClass(411f, 891f)
        )
        val harness = ShellHarness(setWindowSize = { windowSizeClass = it })
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OpenHikesApp(
                    trailMapRenderer = FakeTrailMapRenderer(),
                    entryProviderInstallers = setOf(recordingInstaller),
                    launchConfig = launchConfig,
                    onRequestAutoStartRecording = { harness.autoStartCount += 1 },
                    windowSizeClass = windowSizeClass,
                    shellViewModel = shellViewModel,
                    homeContent = { scope ->
                        HikeLibraryScreen(
                            uiState = HikeLibraryUiState(),
                            searchQuery = scope.searchQueryState.value,
                            showSearchHeader = scope.showsInlineSearch,
                            onSearchQueryChange = scope.onSearchQueryChange,
                            onClearSearch = scope.onClearSearch,
                            onSearchFocusChanged = scope.onSearchFocusChanged,
                            onOpenSettings = scope.onOpenSettings,
                            onOpenHike = scope.onOpenHike,
                            onRequestDelete = {},
                            onConfirmDelete = {},
                            onCancelDelete = {}
                        )
                    }
                )
            }
        }
        return harness
    }

    private fun createShellViewModel(
        walkController: FakeTrailWalkController,
        recordingController: FakeRecordingController,
        launchConfig: LaunchConfig
    ): MapShellViewModel = MapShellViewModel(
        userSettingsRepository = FakeUserSettingsRepository(),
        hikeRepository = FakeHikeRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = MapClaimCoordinator(),
        recordingController = recordingController,
        trailWalkController = walkController,
        routeHighlightState = RouteHighlightState(),
        walkOverlayState = WalkOverlayState(),
        routeEditOverlayState = RouteEditOverlayState(),
        trailDraftOverlayState = TrailDraftOverlayState(),
        mapCameraTracker = MapCameraTracker(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        communityOverlayState = CommunityOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        weatherRepository = FakeWeatherRepository(),
        locationFeed = FakeLocationFeed(),
        hikerPositionFeed = FakeHikerPositionFeed(),
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(launchConfig),
        defaultDispatcher = DefaultOpenHikesDispatchers().default,
        appReviewPrompt = FakeAppReviewPrompt()
    )
}
