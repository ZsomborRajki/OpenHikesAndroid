package app.openhikes.feature.trailmaker

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteElevationSummary
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailStopPlacementHint
import app.openhikes.core.model.TrailStopRecent
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
class TrailMakerScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun noTravelModeIsShownAsChosenUntilTheKeptDrawingIsRead() {
        var uiState by mutableStateOf(TrailMakerUiState(isRestoring = true))
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = uiState,
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = {},
                    onSharePlace = { _, _ -> },
                    onAction = {}
                )
            }
        }
        val hiking = composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftMode(TrailTravelMode.HIKING.id))
        val walking = composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftMode(TrailTravelMode.WALKING.id))
        hiking.assertIsNotSelected()
        walking.assertIsNotSelected()

        uiState = TrailMakerUiState(travelMode = TrailTravelMode.WALKING)

        hiking.assertIsNotSelected()
        walking.assertIsSelected()
    }

    @Test
    fun drawingToggleAnnouncesItsStateAndExplainsHowToMoveTheMap() {
        var drawing by mutableStateOf(false)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = TrailMakerUiState(drawing = drawing),
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = {},
                    onSharePlace = { _, _ -> },
                    onAction = { if (it == TrailMakerAction.ToggleDrawing) drawing = !drawing }
                )
            }
        }
        val pencil = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_DRAW)
        val hint = composeRule.onNodeWithText("Draw the route with one finger. Move the map with two.")
        pencil.assertIsOff().performClick()
        pencil.assertIsOn()
        hint.assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_EMPTY).assertDoesNotExist()
        pencil.performClick()
        hint.assertDoesNotExist()
    }

    @Test
    fun emptyDraftShowsOpenFieldsDisabledSaveAndHidesSnapWhenUnsupported() {
        val actions = mutableListOf<TrailMakerAction>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = TrailMakerUiState(
                        rows = listOf(
                            TrailStopRowItem(
                                slotId = "open-start",
                                position = 0,
                                isOpen = true,
                                waypointId = null,
                                role = TrailStopRole.Start,
                                name = "",
                                distanceMeters = 0.0,
                                arrivingSnap = null,
                                pointNumber = null,
                                canMoveUp = false,
                                canMoveDown = false
                            ),
                            TrailStopRowItem(
                                slotId = "open-end",
                                position = 1,
                                isOpen = true,
                                waypointId = null,
                                role = TrailStopRole.End,
                                name = "",
                                distanceMeters = 0.0,
                                arrivingSnap = null,
                                pointNumber = null,
                                canMoveUp = false,
                                canMoveDown = false
                            )
                        ),
                        canBeSaved = false,
                        isEmpty = true,
                        canSnapToPaths = false
                    ),
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = {},
                    onSharePlace = { _, _ -> },
                    onAction = { actions.add(it) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SAVE).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_OPEN_START).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_OPEN_DESTINATION).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_EMPTY).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SNAP).assertDoesNotExist()
        assertThat(actions).contains(
            TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.Open(TrailStopRole.Start))
        )
    }

    @Test
    fun filledDraftShowsStopsFollowPathsRetryAndModeSelector() {
        val actions = mutableListOf<TrailMakerAction>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = sampleFilledUiState().copy(
                        elevationSummary = RouteElevationSummary(
                            lowMeters = 527.0,
                            highMeters = 700.0,
                            gainMeters = 173.0,
                            lossMeters = 45.0
                        )
                    ),
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = {},
                    onSharePlace = { _, _ -> },
                    onAction = { actions.add(it) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SAVE).assertIsEnabled()
        composeRule.onNodeWithText("Route")
            .assertTextEquals("Route")
            .assert(
                hasStateDescription("2.4 kilometers, 36 minutes, 173 meters of climb, 45 meters of descent")
            )
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftMode("walking")).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPoint(1)).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPointMoveDown(1))
            .assertContentDescriptionEquals("Move Thumsee down")
        composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPointMoveUp(2))
            .assertContentDescriptionEquals("Move Kaitl up")
        composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPointDelete(2)).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETRY).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN).performScrollToKey("follow_paths")
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SNAP).performClick()

        assertThat(actions).containsAtLeast(
            TrailMakerAction.SelectTravelMode(TrailTravelMode.WALKING),
            TrailMakerAction.DeleteStop("w2"),
            TrailMakerAction.RetryRefusedLegs,
            TrailMakerAction.ToggleSnapToPaths(false)
        )
    }

    @Test
    fun coloringCardExplainsAColoringChoiceThatCouldNotBeSaved() {
        var uiState by mutableStateOf(sampleFilledUiState().copy(showsColoringSection = true))
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = uiState,
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = {},
                    onSharePlace = { _, _ -> },
                    onAction = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN).performScrollToKey("on_map")
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_COLORING).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_COLORING_SAVE_ERROR).assertDoesNotExist()

        uiState = uiState.copy(hasColoringSaveError = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN).performScrollToKey("on_map")
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_COLORING_SAVE_ERROR)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun aLineThatNowFollowsOfflinePathsIsSaidPolitelyOnce() {
        var state by mutableStateOf(sampleFilledUiState().copy(worstLegSnap = null))
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = state,
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = {},
                    onSharePlace = { _, _ -> },
                    onAction = {}
                )
            }
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_OFFLINE_PATHS).assertDoesNotExist()

        state = state.copy(followsPathsFromOfflineMaps = true)

        // Below the stops in the route card, off a test screen's height; read where it is.
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_OFFLINE_PATHS)
            .assertExists()
            .assertTextEquals("Now follows paths from offline maps")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun noMappedPathAnOutageAndAnUncheckedConnectorEachSayWhatTheyAre() {
        var state by mutableStateOf(sampleFilledUiState())
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = state,
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = {},
                    onSharePlace = { _, _ -> },
                    onAction = {}
                )
            }
        }
        val leg = composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPoint(2))

        // Each notice sits under the stops, off a test screen's height, so it is read where it is.
        // An outage is worth asking again, so it comes with Try Again.
        composeRule.onNodeWithText("Offline — couldn’t reach OpenStreetMap").assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETRY).assertExists()
        assertThat(leg.spokenState()).endsWith(", Offline — couldn’t reach OpenStreetMap")

        // The map holds no path: a settled answer, so nothing to try again.
        state = state.withArrivingLeg(TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))
        composeRule.onNodeWithText("No mapped path here").assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETRY).assertDoesNotExist()
        assertThat(leg.spokenState()).endsWith(", No mapped path here")

        // A connector to a path no one checked is never shown as routed: it asks for a look.
        state = state.withArrivingLeg(TrailLegSnap.Unmapped(TrailLegGap.ENDPOINT_OFF_NETWORK))
        composeRule.onNodeWithText("Check access between the stops and the route").assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETRY).assertDoesNotExist()
        assertThat(leg.spokenState()).endsWith(", Check access between the stops and the route")
    }

    private fun SemanticsNodeInteraction.spokenState(): String =
        fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.StateDescription) { null }.orEmpty()

    private fun TrailMakerUiState.withArrivingLeg(snap: TrailLegSnap): TrailMakerUiState = copy(
        rows = rows.map { if (it.position == 1) it.copy(arrivingSnap = snap) else it },
        hasRetryableLegs = snap.isRetryable,
        worstLegSnap = snap
    )

    private fun sampleFilledUiState(): TrailMakerUiState = TrailMakerUiState(
        travelMode = TrailTravelMode.HIKING,
        rows = listOf(
            TrailStopRowItem(
                slotId = "p1",
                position = 0,
                isOpen = false,
                waypointId = "w1",
                role = TrailStopRole.Start,
                name = "Thumsee",
                distanceMeters = 0.0,
                arrivingSnap = null,
                pointNumber = 1,
                canMoveUp = false,
                canMoveDown = true
            ),
            TrailStopRowItem(
                slotId = "p2",
                position = 1,
                isOpen = false,
                waypointId = "w2",
                role = TrailStopRole.End,
                name = "Kaitl",
                distanceMeters = 2_400.0,
                arrivingSnap = TrailLegSnap.Refused(TrailLegOutage.OFFLINE),
                pointNumber = 2,
                canMoveUp = true,
                canMoveDown = false
            )
        ),
        distanceMeters = 2_400.0,
        travelTimeSeconds = 2_160.0,
        canBeSaved = true,
        isEmpty = false,
        canSnapToPaths = true,
        snapsToPaths = true,
        hasRetryableLegs = true,
        worstLegSnap = TrailLegSnap.Refused(TrailLegOutage.OFFLINE)
    )

    @Test
    fun stopSearchAndPlaceCardDialogsEmitExpectedActions() {
        val actions = mutableListOf<TrailMakerAction>()
        val recent = TrailStopRecent(
            id = "r1",
            name = "Listsee",
            subtitle = "Bad Reichenhall",
            latitude = 47.73,
            longitude = 12.84
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = TrailMakerUiState(
                        placeCard = TrailPlaceCardState(
                            isDroppedPin = true,
                            waypointId = null,
                            role = null,
                            title = "Dropped Pin",
                            nameForStop = "",
                            distanceAlongRouteMeters = null,
                            coordinate = GeoCoordinate(47.721, 12.825),
                            address = "Thumsee, Bavaria",
                            preferredLegEnds = null
                        )
                    ),
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = {},
                    onSharePlace = { _, _ -> },
                    onAction = { actions.add(it) },
                    stopSearch = {
                        TrailStopSearchUiState(
                            target = TrailStopSearchTarget.Open(TrailStopRole.Start),
                            recents = listOf(recent),
                            myLocationAvailable = true
                        )
                    }
                )
            }
        }

        composeRule.onNodeWithContentDescription("Remove Listsee from recent places").assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_PLACEMENT).assertDoesNotExist()
        composeRule.onNodeWithText("Thumsee, Bavaria").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).performClick()
        assertThat(actions).contains(TrailMakerAction.AddStopFromPlaceCard)
    }

    @Test
    fun placeCardShowsPlacementHintAndMatchingTalkBackStateForAllPlacementTypes() {
        var cardHint by mutableStateOf<TrailStopPlacementHint?>(
            TrailStopPlacementHint.End(beforeReturnLeg = false)
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = sampleFilledUiState().copy(
                        placeCard = TrailPlaceCardState(
                            isDroppedPin = true,
                            waypointId = null,
                            role = null,
                            title = "Dropped Pin",
                            placementHint = cardHint,
                            nameForStop = "",
                            distanceAlongRouteMeters = null,
                            coordinate = GeoCoordinate(47.721, 12.825),
                            address = null,
                            preferredLegEnds = null
                        )
                    ),
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = {},
                    onSharePlace = { _, _ -> },
                    onAction = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_PLACEMENT)
            .assertIsDisplayed()
            .assertTextEquals("New end of the route")
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP)
            .assert(hasText("Add Stop"))
            .assert(hasStateDescription("New end of the route"))

        cardHint = TrailStopPlacementHint.Between(TrailStopRole.Start, TrailStopRole.End)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_PLACEMENT)
            .assertTextEquals("Between Start and Destination")
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP)
            .assert(hasStateDescription("Between Start and Destination"))

        cardHint = TrailStopPlacementHint.End(beforeReturnLeg = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_PLACEMENT)
            .assertTextEquals("Last stop before the way back")
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP)
            .assert(hasStateDescription("Last stop before the way back"))

        cardHint = TrailStopPlacementHint.Between(TrailStopRole.Stop(2), TrailStopRole.Start)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_PLACEMENT)
            .assertTextEquals("Between Stop 2 and Start")
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP)
            .assert(hasStateDescription("Between Stop 2 and Start"))
    }

    @Test
    fun disablesEditingControlsWhileRestoringOrSaving() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = sampleFilledUiState().copy(isSaving = true),
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = {},
                    onSharePlace = { _, _ -> },
                    onAction = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SAVE).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftMode("walking")).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPointDelete(2)).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETRY).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN).performScrollToKey("follow_paths")
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SNAP).assertIsNotEnabled()
    }

    @Test
    fun systemBackChecksTheCurrentDrawingEvenWhenTheLastFrameShowedAStoredOne() {
        var uiState by mutableStateOf(sampleFilledUiState())
        var backCount = 0
        lateinit var dispatcher: OnBackPressedDispatcher
        composeRule.setContent {
            dispatcher = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = uiState,
                    onBack = { backCount += 1 },
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = {},
                    onSharePlace = { _, _ -> },
                    onAction = {}
                )
            }
        }
        composeRule.runOnIdle { dispatcher.onBackPressed() }
        composeRule.runOnIdle { assertThat(backCount).isEqualTo(1) }

        uiState = uiState.copy(isDrawingUnstored = true)
        composeRule.runOnIdle { dispatcher.onBackPressed() }
        composeRule.runOnIdle { assertThat(backCount).isEqualTo(2) }

        uiState = uiState.copy(isClosing = true)
        composeRule.runOnIdle { assertThat(dispatcher.hasEnabledCallbacks()).isFalse() }
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun closeFailureOffersTryAgainOrKeepDrawing() {
        val actions = mutableListOf<TrailMakerAction>()
        var retries = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = sampleFilledUiState().copy(closeFailure = TrailDraftCloseFailure.DISCARD),
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onConfirmSave = {},
                    onRetryClose = { retries += 1 },
                    onSharePlace = { _, _ -> },
                    onAction = { actions.add(it) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE_FAILURE_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("This trail couldn’t be discarded.").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE_FAILURE_RETRY)
            .assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Keep Drawing").assertIsDisplayed().performClick()

        assertThat(retries).isEqualTo(1)
        assertThat(actions).containsExactly(TrailMakerAction.DismissCloseFailure)
    }
}
