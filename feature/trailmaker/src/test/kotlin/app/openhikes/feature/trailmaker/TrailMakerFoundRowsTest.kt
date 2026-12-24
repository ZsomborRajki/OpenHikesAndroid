package app.openhikes.feature.trailmaker

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.testing.TrailPhotoTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The places and photos *Search This Area* found, as rows of Trail Maker's list: only the ones on
 * screen are there, and the list stays where the hiker left it when more arrive.
 */
@RunWith(RobolectricTestRunner::class)
class TrailMakerFoundRowsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var places by mutableStateOf(TrailMakerPlacesState())
    private val actions = mutableListOf<TrailMakerAction>()

    private val list
        get() = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN)

    private fun show(rows: List<TrailFoundPlaceRow>, photoRows: List<TrailFoundPhotoRow> = emptyList()) {
        places = TrailMakerPlacesState(isAvailable = true, rows = rows, photoRows = photoRows)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailMakerScreen(
                    uiState = TrailMakerUiState(places = places, showsColoringSection = true),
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
    }

    @Test
    fun theLastOfTwoHundredPlacesIsComposedOnlyOnceItIsScrolledTo() {
        show(rows = placeRows(200), photoRows = listOf(photoRow("commons:1")))
        list.performScrollToNode(hasTestTag(OpenHikesTestTags.TRAIL_MAKER_PLACES))
        val last = composeRule.onNodeWithTag(OpenHikesTestTags.trailMakerFoundPlace("place-199"))
        val photo = composeRule.onNodeWithTag(TrailPhotoTestTags.trailMakerFoundPhoto("commons:1"))

        last.assertDoesNotExist()
        photo.assertDoesNotExist()

        list.performScrollToNode(hasTestTag(OpenHikesTestTags.trailMakerFoundPlace("place-199")))
        last.assertIsDisplayed().performClick()
        assertThat(actions).containsExactly(TrailMakerAction.OpenFoundPlace("place-199"))
        composeRule.onNodeWithTag(OpenHikesTestTags.trailMakerFoundPlace("place-0")).assertDoesNotExist()

        list.performScrollToNode(hasTestTag(TrailPhotoTestTags.trailMakerFoundPhoto("commons:1")))
        photo.assertIsDisplayed()
    }

    @Test
    fun theListStaysWhereItWasWhenPlacesArriveAbove() {
        val before = placeRows(60)
        show(rows = before)
        list.performScrollToNode(hasTestTag(OpenHikesTestTags.trailMakerFoundPlace("place-30")))
        val row = composeRule.onNodeWithTag(OpenHikesTestTags.trailMakerFoundPlace("place-30"))
        val bounds = row.getBoundsInRoot()

        places = places.copy(rows = List(40) { placeRow("found-since-$it") } + before)

        assertThat(row.getBoundsInRoot()).isEqualTo(bounds)
    }

    @Test
    fun theListStaysWhereItWasWhenMorePhotosJoinTheSpotsOnScreen() {
        val before = List(60) { photoRow("commons:$it") }
        show(rows = emptyList(), photoRows = before)
        list.performScrollToNode(hasTestTag(TrailPhotoTestTags.trailMakerFoundPhoto("commons:30")))
        val bounds = composeRule.onNodeWithTag(TrailPhotoTestTags.trailMakerFoundPhoto("commons:30")).getBoundsInRoot()

        // A second photo at a spot gives it a group's ID; its cover stays. The search found places too.
        places = places.copy(
            rows = placeRows(40),
            photoRows = before.map { it.copy(groupId = "group:${it.coverPhotoId}", count = 2) }
        )

        val grown = composeRule.onNodeWithTag(TrailPhotoTestTags.trailMakerFoundPhoto("group:commons:30"))
        assertThat(grown.getBoundsInRoot()).isEqualTo(bounds)
    }

    @Test
    fun aPlaceAndAPhotoThatShareAnIdAreTwoRowsUnderOneHeading() {
        show(rows = listOf(placeRow("commons:7")), photoRows = listOf(photoRow("commons:7")))

        list.performScrollToNode(hasTestTag(OpenHikesTestTags.TRAIL_MAKER_PLACES))
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_PLACES)
            .assertTextEquals("Search This Area")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        list.performScrollToNode(hasTestTag(OpenHikesTestTags.trailMakerFoundPlace("commons:7")))
        composeRule.onNodeWithTag(OpenHikesTestTags.trailMakerFoundPlace("commons:7")).assertIsDisplayed()
        list.performScrollToNode(hasTestTag(TrailPhotoTestTags.trailMakerFoundPhoto("commons:7")))
        composeRule.onNodeWithTag(TrailPhotoTestTags.trailMakerFoundPhoto("commons:7")).assertIsDisplayed()
    }

    private fun placeRows(count: Int) = List(count) { placeRow("place-$it") }

    private fun placeRow(id: String) =
        TrailFoundPlaceRow(id = id, name = "Hut $id", symbol = TrailPlaceSymbol.SHELTER, isOnTheLine = true)

    private fun photoRow(id: String) = TrailFoundPhotoRow(
        groupId = id,
        coverPhotoId = id,
        coverFilePath = null,
        count = 1,
        capturedAtEpochMillis = 0L,
        isOnTheLine = false
    )
}
