package app.openhikes.feature.trailmaker

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailStopPlacementHint
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class TrailMakerLoopScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val actions = mutableListOf<TrailMakerAction>()

    private fun row(position: Int, role: TrailStopRole, name: String, meters: Double) = TrailStopRowItem(
        slotId = "w$position",
        position = position,
        isOpen = false,
        waypointId = "w$position",
        role = role,
        name = name,
        distanceMeters = meters,
        arrivingSnap = if (position == 0) null else TrailLegSnap.Snapped,
        pointNumber = position + 1,
        canMoveUp = position > 0,
        canMoveDown = position < 2
    )

    private fun threePoints(returnRow: TrailReturnRowState?, closed: Boolean = false) = TrailMakerUiState(
        rows = listOf(
            row(0, TrailStopRole.Start, "Thumsee", 0.0),
            row(1, TrailStopRole.Stop(1), "Hut", 1_200.0),
            row(2, if (closed) TrailStopRole.Stop(2) else TrailStopRole.End, "Viewpoint", 2_400.0)
        ),
        returnRow = returnRow,
        distanceMeters = if (closed) 3_600.0 else 2_400.0,
        canBeSaved = true,
        isEmpty = false
    )

    private fun placeCard(
        isDroppedPin: Boolean,
        offersClosingLoop: Boolean,
        placementHint: TrailStopPlacementHint? = null
    ) = TrailPlaceCardState(
        isDroppedPin = isDroppedPin,
        waypointId = if (isDroppedPin) null else "w0",
        role = if (isDroppedPin) null else TrailStopRole.Start,
        title = if (isDroppedPin) "Dropped Pin" else "Thumsee",
        offersClosingLoop = offersClosingLoop,
        placementHint = placementHint,
        nameForStop = "",
        distanceAlongRouteMeters = null,
        coordinate = GeoCoordinate(47.7185, 12.8300),
        coordinatesText = "47.71850° N, 12.83000° E",
        address = null,
        preferredLegEnds = null
    )

    private var uiState by mutableStateOf(TrailMakerUiState())

    private fun show(initial: TrailMakerUiState) {
        uiState = initial
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = uiState,
                    onBack = {},
                    onCloseRequested = {},
                    onDiscardTrail = {},
                    onKeepForLater = {},
                    onRetryClose = {},
                    onConfirmSave = {},
                    onSharePlace = { _, _ -> },
                    onAction = { actions.add(it) }
                )
            }
        }
    }

    @Test
    fun backToStartIsOfferedUnderAThreePointRouteAndClosesIt() {
        show(threePoints(TrailReturnRowState(isClosed = false)))

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURNS).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN)
            .assertIsDisplayed()
            .assert(hasText("Back to Start"))
        val label = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN)
            .fetchSemanticsNode().config[SemanticsActions.OnClick].label
        assertThat(label).isEqualTo("End the route where it starts")
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN).performClick()

        assertThat(actions).containsExactly(TrailMakerAction.SetReturnsToStart(true))
    }

    @Test
    fun aClosedLoopShowsTheWayBackAndFlagsItWhenNoMappedPathWasFound() {
        show(
            threePoints(
                TrailReturnRowState(isClosed = true, loopDistanceMeters = 3_600.0, wayBackSnap = TrailLegSnap.Snapped),
                closed = true
            )
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURNS)
            .assertIsDisplayed()
            .assert(hasText("Back to Start"))
            .assert(hasText("3.6 km along the route"))
            .assert(hasText("No mapped path here").not())

        uiState = threePoints(
            TrailReturnRowState(
                isClosed = true,
                loopDistanceMeters = 3_600.0,
                wayBackSnap = TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN)
            ),
            closed = true
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURNS).assert(hasText("No mapped path here"))

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN_REMOVE)
            .assertContentDescriptionEquals("Remove Back to Start")
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN_REMOVE).performClick()
        assertThat(actions).containsExactly(TrailMakerAction.SetReturnsToStart(false))
    }

    @Test
    fun theWayBackCannotBeRemovedWhileTheTrailIsSaving() {
        show(
            threePoints(
                TrailReturnRowState(isClosed = true, loopDistanceMeters = 3_600.0, wayBackSnap = TrailLegSnap.Snapped),
                closed = true
            ).copy(isSaving = true)
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN_REMOVE).assertIsNotEnabled()
    }

    @Test
    fun aPinBesideTheStartLeadsWithCloseLoopAndStillOffersAddStop() {
        show(
            threePoints(TrailReturnRowState(isClosed = false))
                .copy(
                    placeCard = placeCard(
                        isDroppedPin = true,
                        offersClosingLoop = true,
                        placementHint = TrailStopPlacementHint.End(beforeReturnLeg = false)
                    )
                )
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_PLACEMENT)
            .assertIsDisplayed()
            .assertTextEquals("Add Stop: New end of the route")
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP)
            .assert(hasStateDescription("New end of the route"))
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_CLOSE_LOOP).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_REMOVE).assertIsDisplayed()
        assertThat(actions)
            .containsExactly(TrailMakerAction.CloseLoopFromPlaceCard, TrailMakerAction.AddStopFromPlaceCard)
            .inOrder()

        uiState = threePoints(TrailReturnRowState(isClosed = false))
            .copy(
                placeCard = placeCard(
                    isDroppedPin = true,
                    offersClosingLoop = false,
                    placementHint = TrailStopPlacementHint.End(beforeReturnLeg = true)
                )
            )
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_CLOSE_LOOP).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_PLACEMENT)
            .assertTextEquals("Last stop before the way back")
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP)
            .assertIsDisplayed()
            .assert(hasStateDescription("Last stop before the way back"))
    }

    @Test
    fun theStartsOwnCardOffersCloseLoopBesideRemoveStop() {
        show(
            threePoints(TrailReturnRowState(isClosed = false))
                .copy(placeCard = placeCard(isDroppedPin = false, offersClosingLoop = true))
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_REMOVE_STOP).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_CLOSE_LOOP).assertIsDisplayed().performClick()

        assertThat(actions).containsExactly(TrailMakerAction.CloseLoopFromPlaceCard)
    }

    @Test
    fun aModeThatCannotBeRoutedIsSaidOnceNotOnEveryLeg() {
        val straight = TrailLegSnap.Unmapped(TrailLegGap.UNSUPPORTED_MODE)
        val loop = threePoints(
            TrailReturnRowState(isClosed = true, loopDistanceMeters = 3_600.0, wayBackSnap = straight),
            closed = true
        )
        show(
            loop.copy(
                rows = loop.rows.map { if (it.position == 0) it else it.copy(arrivingSnap = straight) },
                worstLegSnap = straight
            )
        )

        composeRule.onAllNodesWithText(UNSUPPORTED_NOTICE, substring = true, useUnmergedTree = true)
            .assertCountEquals(1)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURNS)
            .assert(hasText(UNSUPPORTED_NOTICE).not())
        for (point in 2..3) {
            val spoken = composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPoint(point))
                .fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.StateDescription) { null }
            assertThat(spoken.orEmpty()).doesNotContain(UNSUPPORTED_NOTICE)
        }
    }

    private companion object {
        const val UNSUPPORTED_NOTICE =
            "Routes aren’t available for this travel mode, so stops are joined by straight lines"
    }
}
