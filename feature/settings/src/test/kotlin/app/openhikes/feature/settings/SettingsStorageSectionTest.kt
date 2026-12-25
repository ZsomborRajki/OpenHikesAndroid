package app.openhikes.feature.settings

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.UserSettings
import app.openhikes.core.ui.navigation.SettingsCategory
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
class SettingsStorageSectionTest {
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
    fun listsEveryAmountWithTheirTotalAndClearsTheMapCache() {
        var clears = 0
        var openedOfflineMaps = false
        showSettings(
            uiState = loadedState(offlineBytes = 2_000_000_000L, photoBytes = 400_000_000L, cacheBytes = 100_000_000L),
            onClearMapCache = { clears += 1 },
            onOpenOfflineMaps = { openedOfflineMaps = true }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_STORAGE_TOTAL)
            .performScrollTo()
            .assert(hasText("On This Device") and hasText("2.50 GB"))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_PHOTOS_STORAGE_ROW)
            .performScrollTo()
            .assert(hasText("Photos") and hasText("400 MB"))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_MAP_CACHE_ROW)
            .performScrollTo()
            .assert(hasText("Map Cache") and hasText("100 MB"))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_STORAGE_OFFLINE_MAPS)
            .performScrollTo()
            .assert(hasText("Offline Maps") and hasText("2.00 GB") and hasClickAction())
            .performClick()
        assertThat(openedOfflineMaps).isTrue()

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLEAR_MAP_CACHE)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        assertThat(clears).isEqualTo(1)
    }

    @Test
    fun readsMeasuringAndOffersNoClearUntilTheCacheIsMeasured() {
        var clears = 0
        showSettings(
            uiState = loadedState(offlineBytes = 0L, photoBytes = 0L, cacheBytes = null),
            onClearMapCache = { clears += 1 }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_STORAGE_TOTAL)
            .performScrollTo()
            .assert(hasText("…") and hasContentDescription("Measuring"))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_MAP_CACHE_ROW)
            .performScrollTo()
            .assert(hasContentDescription("Measuring"))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_STORAGE_OFFLINE_MAPS)
            .performScrollTo()
            .assert(hasText("No downloads"))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLEAR_MAP_CACHE)
            .performScrollTo()
            .assertIsNotEnabled()
            .performClick()
        assertThat(clears).isEqualTo(0)
    }

    @Test
    fun offersNoClearWhenTheCacheIsEmpty() {
        showSettings(
            uiState = loadedState(offlineBytes = 0L, photoBytes = 0L, cacheBytes = 0L),
            onClearMapCache = {}
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_STORAGE_TOTAL)
            .performScrollTo()
            .assert(hasText("0 B"))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLEAR_MAP_CACHE)
            .performScrollTo()
            .assertIsNotEnabled()
    }

    @Test
    fun offersNoClearWhenTheCacheOnlyTakesTheSpaceOfItsEmptyDatabase() {
        showSettings(
            uiState = loadedState(offlineBytes = 0L, photoBytes = 0L, cacheBytes = 8_192L, canClear = false),
            onClearMapCache = {}
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLEAR_MAP_CACHE)
            .performScrollTo()
            .assertIsNotEnabled()
    }

    @Test
    fun countsTheMapsKeptWithHikesAndTurnsAutoSaveTilesOn() {
        val switches = mutableListOf<Boolean>()
        showSettings(
            uiState = loadedState(
                offlineBytes = 2_000_000_000L,
                photoBytes = 400_000_000L,
                cacheBytes = 100_000_000L,
                keptBytes = 500_000_000L
            ),
            onClearMapCache = {},
            onAutoSaveTilesChange = { switches += it }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_STORAGE_TOTAL)
            .performScrollTo()
            .assert(hasText("3.00 GB"))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_HIKE_MAPS_ROW)
            .performScrollTo()
            .assert(hasText("Maps Saved with Hikes") and hasText("500 MB"))
        composeRule.onNodeWithTag(OpenHikesTestTags.AUTO_SAVE_TILES_TOGGLE)
            .performScrollTo()
            .assertIsOff()
            .performClick()
        assertThat(switches).containsExactly(true)
    }

    @Test
    @Config(qualifiers = "w320dp-h360dp", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun deleteAllSavedTilesAsksFirstAndCancelKeepsThem() {
        var deletes = 0
        showSettings(
            uiState = loadedState(offlineBytes = 0L, photoBytes = 0L, cacheBytes = 0L, keptBytes = 64_000L),
            onClearMapCache = {},
            onDeleteAllKeptTiles = { deletes += 1 }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_DELETE_SAVED_TILES)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.onNodeWithText("Delete every saved map tile?").assertIsDisplayed()
        composeRule.onNodeWithText("Your hikes lose their offline maps", substring = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_DELETE_SAVED_TILES_DIALOG).assertDoesNotExist()
        assertThat(deletes).isEqualTo(0)

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_DELETE_SAVED_TILES).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_DELETE_SAVED_TILES_CONFIRM).performClick()
        assertThat(deletes).isEqualTo(1)
    }

    @Test
    fun deleteAllStillWorksWhenTheClaimsCouldNotBeReadAndTheCacheIsEmpty() {
        var deletes = 0
        showSettings(
            uiState = loadedState(offlineBytes = 0L, photoBytes = 0L, cacheBytes = 0L).copy(hasUnreadTileClaims = true),
            onClearMapCache = {},
            onDeleteAllKeptTiles = { deletes += 1 }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_HIKE_MAPS_ROW).assert(hasText("Not available"))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_STORAGE_TOTAL).assert(hasText("Not available"))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_DELETE_SAVED_TILES)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_DELETE_SAVED_TILES_CONFIRM).performClick()
        assertThat(deletes).isEqualTo(1)
    }

    @Test
    fun partialCountsAreLowerBoundsForBothHikeMapsAndTheTotal() {
        showSettings(
            uiState = loadedState(offlineBytes = 10L, photoBytes = 0L, cacheBytes = 0L, keptBytes = 20L)
                .copy(hasUnreadTileClaims = true),
            onClearMapCache = {}
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_HIKE_MAPS_ROW).assert(hasText("≥ 20 B"))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_STORAGE_TOTAL).assert(hasText("≥ 30 B"))
    }

    @Test
    fun offersNoDeleteAllWhenNothingIsKeptOrCached() {
        showSettings(
            uiState = loadedState(offlineBytes = 0L, photoBytes = 0L, cacheBytes = 0L, keptBytes = 0L),
            onClearMapCache = {}
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_DELETE_SAVED_TILES)
            .performScrollTo()
            .assertIsNotEnabled()
    }

    private fun loadedState(
        offlineBytes: Long,
        photoBytes: Long?,
        cacheBytes: Long?,
        canClear: Boolean = (cacheBytes ?: 0L) > 0L,
        keptBytes: Long? = 0L,
        autoSavesTiles: Boolean = false
    ) = SettingsUiState(
        settings = UserSettings(autoSaveTilesEnabled = autoSavesTiles),
        keptTileBytes = keptBytes,
        appVersion = "0.1.0 (1)",
        offlineInstalledBytes = offlineBytes,
        photoStorageBytes = photoBytes,
        mapCacheBytes = cacheBytes,
        canClearMapCache = canClear,
        isLoaded = true
    )

    private fun showSettings(
        uiState: SettingsUiState,
        onClearMapCache: () -> Unit,
        onOpenOfflineMaps: () -> Unit = {},
        onAutoSaveTilesChange: (Boolean) -> Unit = {},
        onDeleteAllKeptTiles: () -> Unit = {}
    ) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsCategoryScreen(
                    category = SettingsCategory.STORAGE,
                    uiState = uiState,
                    onBack = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {},
                    onOpenOfflineMaps = onOpenOfflineMaps,
                    onClearMapCache = onClearMapCache,
                    onAutoSaveTilesChange = onAutoSaveTilesChange,
                    onDeleteAllKeptTiles = onDeleteAllKeptTiles
                )
            }
        }
    }
}
