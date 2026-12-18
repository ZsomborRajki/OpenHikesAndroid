package app.openhikes.feature.settings

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.BlockedHiker
import app.openhikes.core.testing.android.FakeCommunityBlockListRepository
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeLibraryBackupRepository
import app.openhikes.core.testing.android.FakeMapCacheRepository
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.testing.PublishedHikeTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsBlockedSectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun listsEachBlockedHikerAndUnblocksOneOrEveryone() {
        val blockList = FakeCommunityBlockListRepository(
            listOf(
                BlockedHiker(authorId = "_anna", name = "Anna", blockedAtEpochMillis = 1_720_000_000_000L),
                BlockedHiker(authorId = "_unnamed", name = "", blockedAtEpochMillis = 1_710_000_000_000L),
                BlockedHiker(authorId = "_jonas", name = "Jonas", blockedAtEpochMillis = 1_700_000_000_000L)
            )
        )
        val viewModel = createViewModel(blockList)
        setScreen(viewModel)

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("blocked")
        composeRule.onNodeWithText("Anna").assertIsDisplayed()
        composeRule.onNodeWithText("Hiker who shared without a name").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Their hikes and photos are hidden on this device only. To have something taken down, report it."
        ).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Unblock Anna").performScrollTo().performClick()
        composeRule.waitUntil { blockList.current.none { it.authorId == "_anna" } }
        assertThat(blockList.current.map { it.authorId }).containsExactly("_unnamed", "_jonas").inOrder()

        composeRule.onNodeWithTag(PublishedHikeTestTags.SETTINGS_UNBLOCK_EVERYONE).performScrollTo().performClick()
        composeRule.onNodeWithText("Hikes from everyone on this list will appear again.").assertIsDisplayed()
        composeRule.onNodeWithTag(PublishedHikeTestTags.SETTINGS_UNBLOCK_EVERYONE_CONFIRM).performClick()
        composeRule.waitUntil { blockList.current.isEmpty() }
        composeRule.waitUntil { nodesTagged(PublishedHikeTestTags.SETTINGS_BLOCKED_SECTION) == 0 }
    }

    @Test
    fun showsNoBlockedSectionWhileNobodyIsBlocked() {
        setScreen(createViewModel(FakeCommunityBlockListRepository()))

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("about")
        assertThat(nodesTagged(PublishedHikeTestTags.SETTINGS_BLOCKED_SECTION)).isEqualTo(0)
    }

    private fun setScreen(viewModel: SettingsViewModel) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val uiState by viewModel.uiState.collectAsState()
                SettingsScreen(
                    uiState = uiState,
                    onClose = {},
                    onDistanceUnitChange = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {},
                    onUnblockHiker = viewModel::onUnblockHiker,
                    onUnblockEveryone = viewModel::onUnblockEveryone
                )
            }
        }
    }

    private fun createViewModel(blockList: FakeCommunityBlockListRepository) = SettingsViewModel(
        userSettingsRepository = FakeUserSettingsRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        hikeRepository = FakeHikeRepository(),
        libraryBackupRepository = FakeLibraryBackupRepository(),
        mapCacheRepository = FakeMapCacheRepository(),
        appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
        healthConnectGateway = FakeHealthConnectGateway(),
        communityBlockList = blockList
    )

    private fun nodesTagged(tag: String): Int = composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size
}
