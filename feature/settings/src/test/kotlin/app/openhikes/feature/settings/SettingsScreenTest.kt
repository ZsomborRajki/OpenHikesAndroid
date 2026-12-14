package app.openhikes.feature.settings

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationCredit
import app.openhikes.core.model.LegalLinks
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class SettingsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun displaysDefaultTogglesAndFiresCallbacksOnInteraction() {
        var closed = false
        var selectedUnit: DistanceUnit? = null
        var autoPauseChanged: Boolean? = null
        var savePhotosChanged: Boolean? = null

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsScreen(
                    uiState = SettingsUiState(
                        settings = UserSettings(),
                        appVersion = "0.1.0 (1)",
                        isLoaded = true
                    ),
                    onClose = { closed = true },
                    onDistanceUnitChange = { selectedUnit = it },
                    onAutoPauseChange = { autoPauseChanged = it },
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = { savePhotosChanged = it },
                    onOpenUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.DISTANCE_UNIT_METRIC).assertIsOn()
        composeRule.onNodeWithTag(OpenHikesTestTags.DISTANCE_UNIT_IMPERIAL).assertIsOff()

        composeRule.onNodeWithTag(OpenHikesTestTags.AUTO_PAUSE_TOGGLE).assertIsOn().performClick()
        assertThat(autoPauseChanged).isFalse()

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_REMINDERS_TOGGLE).performScrollTo().assertIsOn()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIVE_UPDATES_TOGGLE).performScrollTo().assertIsOn()
        composeRule.onNodeWithTag(OpenHikesTestTags.KEEP_SCREEN_AWAKE_TOGGLE).performScrollTo().assertIsOff()

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("offline_photos")
        composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE)
            .performScrollTo()
            .assertIsOff()
            .performClick()
        assertThat(savePhotosChanged).isTrue()

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("units")
        composeRule.onNodeWithTag(OpenHikesTestTags.DISTANCE_UNIT_IMPERIAL).performScrollTo().performClick()
        assertThat(selectedUnit).isEqualTo(DistanceUnit.IMPERIAL)

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLOSE).performClick()
        assertThat(closed).isTrue()
    }

    @Test
    @Config(qualifiers = "w411dp-h3000dp")
    fun offersOnlySwitchesTheAppHonors() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsScreen(
                    uiState = SettingsUiState(
                        settings = UserSettings(),
                        appVersion = "0.1.0 (1)",
                        isLoaded = true
                    ),
                    onClose = {},
                    onDistanceUnitChange = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {}
                )
            }
        }

        // The window is tall enough for every section, so the switches found are all there are.
        composeRule.onNodeWithTag(OpenHikesTestTags.APP_VERSION_ROW).assertExists()
        val offeredSwitches = composeRule
            .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .fetchSemanticsNodes()
            .map { node -> node.config[SemanticsProperties.TestTag] }

        assertThat(offeredSwitches).containsExactly(
            OpenHikesTestTags.AUTO_PAUSE_TOGGLE,
            OpenHikesTestTags.HIKE_REMINDERS_TOGGLE,
            OpenHikesTestTags.LIVE_UPDATES_TOGGLE,
            OpenHikesTestTags.KEEP_SCREEN_AWAKE_TOGGLE,
            OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE
        ).inOrder()
        composeRule.onNodeWithText("Auto-Save Tiles").assertDoesNotExist()
    }

    @Test
    fun aboutSectionExposesAndroidLegalLinksRepositoryAndVersion() {
        val openedUrls = mutableListOf<String>()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsScreen(
                    uiState = SettingsUiState(
                        settings = UserSettings(),
                        appVersion = "0.1.0 (1)",
                        isLoaded = true
                    ),
                    onClose = {},
                    onDistanceUnitChange = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = { openedUrls.add(it) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("about")
        composeRule.onNodeWithTag(OpenHikesTestTags.PRIVACY_POLICY_LINK).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TERMS_LINK).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PROJECT_GITHUB_LINK).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CREDIT_LINK).performScrollTo().performClick()
        composeRule.onNodeWithText(ElevationCredit.NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.APP_VERSION_ROW).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("0.1.0 (1)").assertIsDisplayed()

        assertThat(openedUrls).containsExactly(
            LegalLinks.PRIVACY_POLICY_URL,
            LegalLinks.TERMS_URL,
            LegalLinks.GITHUB_REPOSITORY_URL,
            ElevationCredit.PRODUCT_PAGE_URL
        ).inOrder()
    }

    @Test
    fun displaysSaveErrorBannerAndTriggersRetryAndDismissCallbacks() {
        var retried = false
        var dismissed = false

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsScreen(
                    uiState = SettingsUiState(
                        settings = UserSettings(),
                        appVersion = "0.1.0 (1)",
                        isLoaded = true,
                        saveError = SettingsSaveError(id = 1L)
                    ),
                    onClose = {},
                    onDistanceUnitChange = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onRetrySave = { retried = true },
                    onDismissSaveError = { dismissed = true },
                    onOpenUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SAVE_ERROR).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_RETRY_SAVE).performClick()
        assertThat(retried).isTrue()

        composeRule.onNodeWithText("Dismiss").performClick()
        assertThat(dismissed).isTrue()
    }

    @Test
    fun displaysNamedSettingForSingleSaveError() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsScreen(
                    uiState = SettingsUiState(
                        settings = UserSettings(),
                        appVersion = "0.1.0 (1)",
                        isLoaded = true,
                        saveError = SettingsSaveError(
                            id = 1L,
                            failedPreferences = setOf(SettingsPreference.SAVE_PHOTOS_TO_LIBRARY)
                        )
                    ),
                    onClose = {},
                    onDistanceUnitChange = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SAVE_ERROR).assertIsDisplayed()
        composeRule.onNodeWithText("Couldn’t save “Also Save to Photos”. Check available storage and try again.")
            .assertIsDisplayed()
    }

    @Test
    fun displaysPluralCountForMultipleSaveErrors() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsScreen(
                    uiState = SettingsUiState(
                        settings = UserSettings(),
                        appVersion = "0.1.0 (1)",
                        isLoaded = true,
                        saveError = SettingsSaveError(
                            id = 2L,
                            failedPreferences = setOf(
                                SettingsPreference.SAVE_PHOTOS_TO_LIBRARY,
                                SettingsPreference.AUTO_PAUSE
                            )
                        )
                    ),
                    onClose = {},
                    onDistanceUnitChange = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SAVE_ERROR).assertIsDisplayed()
        composeRule.onNodeWithText("Couldn’t save 2 settings. Check available storage and try again.")
            .assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun keepsFailedWriteBannerAndRetryWorkingAfterDifferentPreferenceSaves() {
        val repository = FakeUserSettingsRepository().apply {
            nextWriteFailure = IOException("Disk full")
        }
        val viewModel = SettingsViewModel(
            userSettingsRepository = repository,
            offlineCountryRepository = FakeOfflineCountryRepository(),
            hikeRepository = FakeHikeRepository(),
            appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1)
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val uiState by viewModel.uiState.collectAsState()
                SettingsScreen(
                    uiState = uiState,
                    onClose = {},
                    onDistanceUnitChange = viewModel::onDistanceUnitChange,
                    onAutoPauseChange = viewModel::onAutoPauseChange,
                    onHikeRemindersChange = viewModel::onHikeRemindersChange,
                    onLiveUpdatesChange = viewModel::onLiveUpdatesChange,
                    onKeepScreenAwakeChange = viewModel::onKeepScreenAwakeChange,
                    onSavePhotosToLibraryChange = viewModel::onSavePhotosToLibraryChange,
                    onRetrySave = viewModel::onRetrySave,
                    onDismissSaveError = viewModel::onDismissSaveError,
                    onOpenUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("offline_photos")
        composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE).performScrollTo().performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SAVE_ERROR))
        composeRule.onNodeWithText("Couldn’t save “Also Save to Photos”. Check available storage and try again.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE).assertIsOff()

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("recording")
        composeRule.onNodeWithTag(OpenHikesTestTags.AUTO_PAUSE_TOGGLE).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.AUTO_PAUSE_TOGGLE).assertIsOff()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SAVE_ERROR).assertIsDisplayed()

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_RETRY_SAVE).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.SETTINGS_SAVE_ERROR))
        composeRule.onNodeWithTag(OpenHikesTestTags.AUTO_PAUSE_TOGGLE).assertIsOff()

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("offline_photos")
        composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE).performScrollTo().assertIsOn()
    }

    @Test
    fun liveUpdatesRowExplainsPromotionAndRegularOngoingNotification() {
        var liveUpdatesChanged: Boolean? = null

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsScreen(
                    uiState = SettingsUiState(
                        settings = UserSettings(liveUpdatesEnabled = true),
                        appVersion = "0.1.0 (1)",
                        isLoaded = true
                    ),
                    onClose = {},
                    onDistanceUnitChange = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = { liveUpdatesChanged = it },
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.LIVE_UPDATES_TOGGLE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsOn()
            .assert(hasText("Live Updates"))
            .assert(
                hasText(
                    "Asks Android 16+ to promote your hike notification to the status bar and lock screen " +
                        "while recording or following. When turned off or unavailable, a regular ongoing " +
                        "notification still shows distance, time, and progress."
                )
            )
            .performClick()

        assertThat(liveUpdatesChanged).isFalse()
    }
}
