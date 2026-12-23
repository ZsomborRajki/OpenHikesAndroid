package app.openhikes.shell

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * The status and navigation bar icons over the full-screen search, which is a window of its own and
 * so takes nothing from what the shell sets on the activity's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapTopSearchStatusBarTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w411dp-h891dp-port-night")
    fun theBarsAreLightOverTheDarkSearch() {
        val bars = openSearchBars()

        assertThat(bars.isAppearanceLightStatusBars).isFalse()
        assertThat(bars.isAppearanceLightNavigationBars).isFalse()
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port-notnight")
    fun theBarsAreDarkOverTheLightSearch() {
        val bars = openSearchBars()

        assertThat(bars.isAppearanceLightStatusBars).isTrue()
        assertThat(bars.isAppearanceLightNavigationBars).isTrue()
    }

    private fun openSearchBars(): WindowInsetsControllerCompat {
        val isSearchActive = mutableStateOf(false)
        val scope = ShellHomeScope(
            searchQueryState = mutableStateOf(""),
            isSearchActiveState = isSearchActive,
            isSheetCoveringMapState = mutableStateOf(false),
            onSearchQueryChange = {},
            onClearSearch = {},
            onSearchFocusChanged = {},
            onTopSearchExpandedChange = { isSearchActive.value = it },
            onOpenSettings = {},
            onOpenHike = {},
            onHikeDeleted = {}
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapTopSearchBar(
                    scope = scope,
                    isSearchActive = isSearchActive.value,
                    currentQuery = { "" },
                    content = ShellTopSearchContent()
                )
            }
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).assertIsDisplayed()
        val window = checkNotNull(ShadowDialog.getLatestDialog()?.window)
        return WindowCompat.getInsetsController(window, window.decorView)
    }
}
