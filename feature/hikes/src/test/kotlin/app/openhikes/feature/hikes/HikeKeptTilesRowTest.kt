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
import app.openhikes.core.model.KeptTileRoom
import app.openhikes.core.model.KeptTileShortfall
import app.openhikes.core.model.KeptTileSource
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
 * notice is read once, with the amount, says only what is true of this hike (whether there is room
 * for what it misses, on which map, and whether other hikes' tiles could free any), keeps
 * "Auto-saving tiles…" while that is true too, and the delete button stays a control of its own.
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
    fun noRoomIsReadOnceWithTheAmountAndTheDeleteButtonStaysItsOwn() {
        var deletes = 0
        show(
            HikeKeptTilesState(
                tileCount = 412,
                bytes = 18_400_000L,
                isSaving = true,
                shortfall = shortfall(KeptTileRoom.NONE),
                savingQuota = KeptTileQuota.STADIA
            ),
            onDelete = { deletes += 1 }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_OFFLINE_TILES_ROW)
            .assert(hasText("Offline tiles") and hasText("18.4 MB") and hasText(NO_ROOM_NOTICE))
        assertThat(composeRule.onAllNodes(hasText(NO_ROOM_NOTICE)).fetchSemanticsNodes()).hasSize(1)
        // On a Stadia map with no room for what this hike misses, nothing more of it is being saved.
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_AUTO_SAVE_NOTE).assertDoesNotExist()

        composeRule.onNodeWithContentDescription("Delete this hike’s offline tiles")
            .assert(hasClickAction())
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()
        assertThat(deletes).isEqualTo(1)
    }

    @Test
    fun aMapWithNoAllowanceGoesOnSayingItSavesTilesBesideTheNotice() {
        show(
            HikeKeptTilesState(
                tileCount = 412,
                bytes = 18_400_000L,
                isSaving = true,
                shortfall = shortfall(KeptTileRoom.NONE),
                savingQuota = null
            )
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_OFFLINE_TILES_ROW).assert(hasText(NO_ROOM_NOTICE))
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_AUTO_SAVE_NOTE)
            .assert(hasText("Auto-saving tiles near the trail as you browse (412 so far)."))
    }

    @Test
    fun aHikeThatHoldsTheAllowanceAloneIsNotToldToDeleteAnotherHikesTiles() {
        show(HikeKeptTilesState(tileCount = 900, bytes = 45_000_000L, shortfall = shortfall(KeptTileRoom.NONE, false)))

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_OFFLINE_TILES_ROW)
            .assert(hasText(ONLY_THIS_HIKE_NOTICE))
        assertThat(composeRule.onAllNodes(hasText(NO_ROOM_NOTICE)).fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun roomForAllOfItNamesTheMapsItsMissingTilesBelongTo() {
        show(
            HikeKeptTilesState(
                tileCount = 12,
                bytes = 640_000L,
                isSaving = true,
                shortfall = shortfall(
                    KeptTileRoom.ALL,
                    roomSources = setOf(KeptTileSource.STAMEN_TERRAIN, KeptTileSource.STADIA_OUTDOORS)
                ),
                savingQuota = KeptTileQuota.STADIA
            )
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_OFFLINE_TILES_ROW).assert(hasText(ROOM_NOTICE))
        assertThat(composeRule.onAllNodes(hasText(NO_ROOM_NOTICE)).fetchSemanticsNodes()).isEmpty()
        // With room, the map shown goes on saving.
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_AUTO_SAVE_NOTE)
            .assert(hasText("Auto-saving tiles near the trail as you browse (12 so far)."))
    }

    @Test
    fun roomForPartOfItNamesOnlyTheMapWhoseTilesFit() {
        show(
            HikeKeptTilesState(
                shortfall = shortfall(KeptTileRoom.SOME, roomSources = setOf(KeptTileSource.STAMEN_TERRAIN))
            )
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_OFFLINE_TILES_ROW)
            .assert(hasText(ROOM_FOR_SOME_NOTICE))
    }

    @Test
    fun aHikeWithNothingKeptButSomethingMissingStillShowsTheRowWithNothingToDelete() {
        show(HikeKeptTilesState(shortfall = shortfall(KeptTileRoom.NONE)))

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_OFFLINE_TILES_ROW)
            .assert(hasText("0 B") and hasText(NO_ROOM_NOTICE))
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

    private fun shortfall(
        room: KeptTileRoom,
        othersHoldTiles: Boolean = true,
        roomSources: Set<KeptTileSource> = emptySet()
    ) = KeptTileShortfall(
        quota = KeptTileQuota.STADIA,
        tileCount = 37,
        room = room,
        roomSources = roomSources,
        othersHoldTiles = othersHoldTiles
    )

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
        const val NO_ROOM_NOTICE = "Part of the map around this hike isn’t saved: Stadia Outdoors and Stamen " +
            "Terrain share 45.0 MB for saved tiles on this device, and there’s no room left for it. Deleting " +
            "other hikes’ saved tiles frees room."
        const val ONLY_THIS_HIKE_NOTICE = "Part of the map around this hike isn’t saved: Stadia Outdoors and " +
            "Stamen Terrain share 45.0 MB for saved tiles on this device, and this hike’s own saved tiles fill all " +
            "of it, so the rest can’t be saved with these maps."
        const val ROOM_NOTICE = "Part of the map around this hike isn’t saved yet. There’s room for it now: it " +
            "can be saved the next time the map downloads it from Stadia Outdoors or Stamen Terrain while this " +
            "hike is open and Auto-Save Tiles is on."
        const val ROOM_FOR_SOME_NOTICE = "Part of the map around this hike isn’t saved yet. There’s room for " +
            "some of it now: that part can be saved the next time the map downloads it from Stamen Terrain " +
            "while this hike is open and Auto-Save Tiles is on."
    }
}
