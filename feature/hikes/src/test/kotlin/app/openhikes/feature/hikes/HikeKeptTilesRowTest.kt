package app.openhikes.feature.hikes

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileQuota
import app.openhikes.core.model.KeptTileShortfall
import app.openhikes.core.model.MapChrome
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The hike's kept-tiles row when a map's allowance had no room for part of the map around it: the
 * notice is read once, with the amount, and the delete button stays a control of its own.
 */
@RunWith(RobolectricTestRunner::class)
class HikeKeptTilesRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var defaultLocale: Locale

    @Before
    fun pinLocale() {
        defaultLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    @After
    fun restoreLocale() {
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun aFullAllowanceIsReadOnceWithTheAmountAndTheDeleteButtonStaysItsOwn() {
        var deletes = 0
        show(
            HikeKeptTilesState(
                tileCount = 412,
                bytes = 18_400_000L,
                isSaving = true,
                shortfall = shortfall(isFull = true)
            ),
            onDelete = { deletes += 1 }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_OFFLINE_TILES_ROW)
            .assert(hasText("Offline tiles") and hasText("18.4 MB") and hasText(FULL_NOTICE))
        assertThat(composeRule.onAllNodes(hasText(FULL_NOTICE)).fetchSemanticsNodes()).hasSize(1)
        // "Auto-saving tiles…" would say the opposite of the notice.
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_AUTO_SAVE_NOTE).assertDoesNotExist()

        composeRule.onNodeWithContentDescription("Delete this hike’s offline tiles")
            .assert(hasClickAction())
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()
        assertThat(deletes).isEqualTo(1)
    }

    @Test
    fun roomAgainSaysHowTheMissingPartIsSaved() {
        show(HikeKeptTilesState(tileCount = 12, bytes = 640_000L, shortfall = shortfall(isFull = false)))

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_OFFLINE_TILES_ROW)
            .assert(hasText(ROOM_AGAIN_NOTICE))
        assertThat(composeRule.onAllNodes(hasText(FULL_NOTICE)).fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun aHikeWithNothingKeptButSomethingMissingStillShowsTheRowWithNothingToDelete() {
        show(HikeKeptTilesState(shortfall = shortfall(isFull = true)))

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_OFFLINE_TILES_ROW)
            .assert(hasText("0 B") and hasText(FULL_NOTICE))
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_DELETE_OFFLINE_TILES).assertDoesNotExist()
    }

    @Test
    fun aCompleteHikeCarriesNoNotice() {
        show(HikeKeptTilesState(tileCount = 412, bytes = 18_400_000L, isSaving = true))

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_KEPT_TILES_SHORTFALL, useUnmergedTree = true)
            .assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_AUTO_SAVE_NOTE)
            .assert(hasText("Auto-saving tiles near the trail as you browse (412 so far)."))
    }

    private fun shortfall(isFull: Boolean) = KeptTileShortfall(KeptTileQuota.STADIA, tileCount = 37, isFull = isFull)

    private fun show(keptTiles: HikeKeptTilesState, onDelete: () -> Unit = {}) {
        val hike =
            Hike(id = HikeId("kept-tiles"), title = "Thumsee Loop", distanceMeters = 6_400.0, dateEpochMillis = 0L)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeOnMapCard(
                    hike = hike,
                    mapChrome = MapChrome.LIGHT,
                    onOpenRouteStyle = {},
                    keptTiles = keptTiles,
                    onDeleteKeptTiles = onDelete
                )
            }
        }
    }

    private companion object {
        const val FULL_NOTICE = "Part of the map around this hike isn’t saved: Stadia Outdoors and Stamen " +
            "Terrain share 45.0 MB for saved tiles on this device, and it’s full. Deleting another hike’s saved " +
            "tiles frees room."
        const val ROOM_AGAIN_NOTICE = "Part of the map around this hike isn’t saved yet. There’s room for it " +
            "again: view the map near the trail on Stadia Outdoors or Stamen Terrain with Auto-Save Tiles on to " +
            "save it."
    }
}
