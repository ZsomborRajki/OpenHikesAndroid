package app.openhikes.feature.offlinemaps

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class OfflineMapsHoldingsErrorScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun rendersBuildUnavailableDistinctFromUnreadableHoldings() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OfflineMapsScreen(
                    uiState = OfflineMapsUiState(
                        isAvailable = false,
                        isPrepared = true,
                        holdings = OfflineHoldingsState.READY
                    ),
                    onBack = {},
                    onSearchQueryChange = {},
                    onClearSearch = {},
                    onSortChange = {},
                    onToggleGroup = {},
                    onSelectCountry = {},
                    onSetIncludesDetail = {},
                    onSetIncludesElevation = {},
                    onUseOpenHikesMap = {},
                    onDownload = {},
                    onRetry = {},
                    onRepair = {},
                    onCancel = {},
                    onDelete = {},
                    onExtend = {},
                    onTrim = {},
                    onRefresh = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_UNAVAILABLE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_HOLDINGS_ERROR).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).assertDoesNotExist()
    }

    @Test
    fun rendersUnreadableLocalDownloadListWithTryAgainEvenInShortSidePanel() {
        var uiState by mutableStateOf(
            OfflineMapsUiState(
                isAvailable = false,
                isPrepared = false,
                holdings = OfflineHoldingsState.UNREADABLE
            )
        )
        var retries = 0

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.size(width = 300.dp, height = 360.dp)) {
                    OfflineMapsScreen(
                        uiState = uiState,
                        onBack = {},
                        onSearchQueryChange = {},
                        onClearSearch = {},
                        onSortChange = {},
                        onToggleGroup = {},
                        onSelectCountry = {},
                        onSetIncludesDetail = {},
                        onSetIncludesElevation = {},
                        onUseOpenHikesMap = {},
                        onDownload = {},
                        onRetry = {},
                        onRepair = {},
                        onCancel = {},
                        onDelete = {},
                        onExtend = {},
                        onTrim = {},
                        onRefresh = { retries += 1 }
                    )
                }
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_HOLDINGS_ERROR).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_UNAVAILABLE).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_LOAD_ERROR).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SEARCH).assertDoesNotExist()
        composeRule.onNodeWithText("Couldn’t Open Local Download List").assertIsDisplayed()
        composeRule.onNodeWithText("local download list", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertThat(retries).isEqualTo(1)

        uiState = uiState.copy(isRetryingHoldingsRead = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).assertIsNotEnabled()
        uiState = uiState.copy(isRetryingHoldingsRead = false, isRetryingCatalogRefresh = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).assertIsNotEnabled()
        uiState = uiState.copy(isRetryingCatalogRefresh = false)
        composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).assertIsEnabled()
    }
}
