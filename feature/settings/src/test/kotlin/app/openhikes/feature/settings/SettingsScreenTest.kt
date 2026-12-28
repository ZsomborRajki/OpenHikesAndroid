package app.openhikes.feature.settings

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.ElevationCredit
import app.openhikes.core.model.InterruptedBackupFile
import app.openhikes.core.model.LegalLinks
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.android.FakeBackgroundTrailTracking
import app.openhikes.core.testing.android.FakeDriveSync
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeLibraryBackupRepository
import app.openhikes.core.testing.android.FakeMapCacheRepository
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.SettingsCategory
import app.openhikes.core.ui.testing.BackgroundTrailTrackingTestTags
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
        var category by mutableStateOf(SettingsCategory.HIKING)
        var wentBack = false
        var autoPauseChanged: Boolean? = null
        var junctionWarningsChanged: Boolean? = null
        var savePhotosChanged: Boolean? = null
        var commonsPhotosChanged: Boolean? = null

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsCategoryScreen(
                    category = category,
                    uiState = SettingsUiState(
                        settings = UserSettings(),
                        appVersion = "0.1.0 (1)",
                        isLoaded = true
                    ),
                    onBack = { wentBack = true },
                    onAutoPauseChange = { autoPauseChanged = it },
                    onJunctionWarningsChange = { junctionWarningsChanged = it },
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = { savePhotosChanged = it },
                    onOpenUrl = {},
                    onCommonsPhotosChange = { commonsPhotosChanged = it }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).assertIsDisplayed()
        composeRule.onNodeWithText("Metric").assertDoesNotExist()
        composeRule.onNodeWithText("Imperial").assertDoesNotExist()

        composeRule.onNodeWithTag(OpenHikesTestTags.AUTO_PAUSE_TOGGLE).assertIsOn().performClick()
        assertThat(autoPauseChanged).isFalse()

        // Off until the hiker turns it on, for the voice on the phone and the taps on the watch alike.
        composeRule.onNodeWithTag(OpenHikesTestTags.JUNCTION_WARNINGS_TOGGLE)
            .performScrollTo()
            .assertIsOff()
            .performClick()
        assertThat(junctionWarningsChanged).isTrue()

        composeRule.onNodeWithTag(OpenHikesTestTags.KEEP_SCREEN_AWAKE_TOGGLE).performScrollTo().assertIsOff()

        category = SettingsCategory.NOTIFICATIONS
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_REMINDERS_TOGGLE).performScrollTo().assertIsOn()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIVE_UPDATES_TOGGLE).performScrollTo().assertIsOn()

        category = SettingsCategory.HEALTH_PHOTOS
        composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE)
            .performScrollTo()
            .assertIsOff()
            .performClick()
        assertThat(savePhotosChanged).isTrue()

        // On until the hiker turns it off.
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMONS_PHOTOS_TOGGLE)
            .performScrollTo()
            .assertIsOn()
            .performClick()
        assertThat(commonsPhotosChanged).isFalse()

        category = SettingsCategory.HIKING

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).performClick()
        assertThat(wentBack).isTrue()
    }

    @Test
    @Config(qualifiers = "w411dp-h3000dp")
    fun offersOnlySwitchesTheAppHonors() {
        var category by mutableStateOf(SettingsCategory.HIKING)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsCategoryScreen(
                    category = category,
                    uiState = SettingsUiState(
                        settings = UserSettings(),
                        appVersion = "0.1.0 (1)",
                        isLoaded = true
                    ),
                    onBack = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {}
                )
            }
        }

        // A tall viewport includes every switch, even when a page would scroll on the phone.
        val offeredSwitches = SettingsCategory.entries.flatMap { page ->
            category = page
            composeRule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
                .fetchSemanticsNodes()
                .map { node -> node.config[SemanticsProperties.TestTag] }
        }

        assertThat(offeredSwitches).containsExactly(
            OpenHikesTestTags.AUTO_PAUSE_TOGGLE,
            OpenHikesTestTags.JUNCTION_WARNINGS_TOGGLE,
            OpenHikesTestTags.KEEP_SCREEN_AWAKE_TOGGLE,
            OpenHikesTestTags.HIKE_REMINDERS_TOGGLE,
            OpenHikesTestTags.LIVE_UPDATES_TOGGLE,
            BackgroundTrailTrackingTestTags.TOGGLE,
            OpenHikesTestTags.SAVES_HIKES_TO_HEALTH_CONNECT_TOGGLE,
            OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE,
            OpenHikesTestTags.COMMONS_PHOTOS_TOGGLE,
            OpenHikesTestTags.AUTO_SAVE_TILES_TOGGLE
        ).inOrder()
    }

    @Test
    fun aboutSectionExposesAndroidLegalLinksRepositoryAndVersion() {
        val openedUrls = mutableListOf<String>()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsCategoryScreen(
                    category = SettingsCategory.ABOUT,
                    uiState = SettingsUiState(
                        settings = UserSettings(),
                        appVersion = "0.1.0 (1)",
                        isLoaded = true
                    ),
                    onBack = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = { openedUrls.add(it) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.PRIVACY_POLICY_LINK).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TERMS_LINK).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SUPPORT_LINK).performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals("Support, Opens in browser")
            .performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PROJECT_GITHUB_LINK).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CREDIT_LINK).performScrollTo().performClick()
        composeRule.onNodeWithText(ElevationCredit.NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.APP_VERSION_ROW).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("0.1.0 (1)").assertIsDisplayed()
        composeRule.onNodeWithText("For help or feedback, use Support. Please include the version above.")
            .performScrollTo().assertIsDisplayed()

        assertThat(openedUrls).containsExactly(
            "https://openhikes.app/privacy/",
            "https://openhikes.app/terms/",
            "https://openhikes.app/support/",
            LegalLinks.GITHUB_REPOSITORY_URL,
            ElevationCredit.PRODUCT_PAGE_URL
        ).inOrder()
    }

    @Test
    @Config(qualifiers = "de-rAT")
    fun aboutSectionOpensTheDocumentsInTheLanguageTheScreenIsIn() {
        val openedUrls = mutableListOf<String>()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsCategoryScreen(
                    category = SettingsCategory.ABOUT,
                    uiState = SettingsUiState(
                        settings = UserSettings(),
                        appVersion = "0.1.0 (1)",
                        isLoaded = true
                    ),
                    onBack = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = { openedUrls.add(it) }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.PRIVACY_POLICY_LINK).performScrollTo()
            .assertTextEquals("Datenschutzerklärung")
            .performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.TERMS_LINK).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SUPPORT_LINK).performScrollTo().performClick()

        assertThat(openedUrls).containsExactly(
            "https://openhikes.app/de/privacy/",
            "https://openhikes.app/de/terms/",
            "https://openhikes.app/de/support/"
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
                    onOpenCategory = {},
                    onOpenOfflineMaps = {},
                    onRetrySave = { retried = true },
                    onDismissSaveError = { dismissed = true }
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
                    onOpenCategory = {},
                    onOpenOfflineMaps = {}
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
                    onOpenCategory = {},
                    onOpenOfflineMaps = {}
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
        var category by mutableStateOf(SettingsCategory.HEALTH_PHOTOS)
        val repository = FakeUserSettingsRepository().apply {
            nextWriteFailure = IOException("Disk full")
        }
        val viewModel = SettingsViewModel(
            userSettingsRepository = repository,
            offlineCountryRepository = FakeOfflineCountryRepository(),
            hikeRepository = FakeHikeRepository(),
            libraryBackupRepository = FakeLibraryBackupRepository(),
            driveSync = FakeDriveSync(),
            mapCacheRepository = FakeMapCacheRepository(),
            appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
            healthConnectGateway = FakeHealthConnectGateway(),
            motionSensorAccess = FakeMotionSensorAccess(),
            backgroundTrailTracking = FakeBackgroundTrailTracking(),
            keptTileStore = FakeKeptTileStore(),
            trailWalkController = FakeTrailWalkController()
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val uiState by viewModel.uiState.collectAsState()
                SettingsCategoryScreen(
                    category = category,
                    uiState = uiState,
                    onBack = {},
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

        composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE).performScrollTo().performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SAVE_ERROR))
        composeRule.onNodeWithText("Couldn’t save “Also Save to Photos”. Check available storage and try again.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE).assertIsOff()

        category = SettingsCategory.HIKING
        composeRule.onNodeWithTag(OpenHikesTestTags.AUTO_PAUSE_TOGGLE).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.AUTO_PAUSE_TOGGLE).assertIsOff()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SAVE_ERROR).assertIsDisplayed()

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_RETRY_SAVE).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.SETTINGS_SAVE_ERROR))
        composeRule.onNodeWithTag(OpenHikesTestTags.AUTO_PAUSE_TOGGLE).assertIsOff()

        category = SettingsCategory.HEALTH_PHOTOS
        composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE).performScrollTo().assertIsOn()
    }

    @Test
    fun liveUpdatesRowExplainsPromotionAndRegularOngoingNotification() {
        var liveUpdatesChanged: Boolean? = null

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsCategoryScreen(
                    category = SettingsCategory.NOTIFICATIONS,
                    uiState = SettingsUiState(
                        settings = UserSettings(liveUpdatesEnabled = true),
                        appVersion = "0.1.0 (1)",
                        isLoaded = true
                    ),
                    onBack = {},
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

    @Test
    fun backupSectionStartsBothPickersAndLocksThemWhileAnOperationRuns() {
        var uiState by mutableStateOf(
            SettingsUiState(appVersion = "0.1.0 (1)", isLoaded = true, libraryToBackUp = LibraryToBackUp.EMPTY)
        )
        var libraryBackup by mutableStateOf<LibraryBackupState>(LibraryBackupState.Idle)
        var backUpClicks = 0
        var restoreClicks = 0
        setBackupContent(
            uiState = { uiState },
            libraryBackup = { libraryBackup },
            onBackUp = { backUpClicks += 1 },
            onRestore = { restoreClicks += 1 }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY).performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("No hikes to back up yet.").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_RESTORE_LIBRARY).assertIsEnabled().performClick()
        assertThat(restoreClicks).isEqualTo(1)

        uiState = uiState.copy(libraryToBackUp = LibraryToBackUp.HAS_HIKES)
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY).assertIsEnabled().performClick()
        assertThat(backUpClicks).isEqualTo(1)

        libraryBackup = LibraryBackupState.Running(
            LibraryBackupOperation.BACK_UP,
            completedHikes = 2,
            totalHikes = 5
        )
        composeRule.onNodeWithText("Backing up 2 of 5 hikes…").assertIsDisplayed()
        composeRule.onNodeWithText("Keep OpenHikes open until it’s done.").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_PROGRESS).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_RESTORE_LIBRARY).assertIsNotEnabled()
    }

    @Test
    fun backupSectionSaysThatTheSavedHikesCouldNotBeOpenedRatherThanThatThereAreNone() {
        var library by mutableStateOf(LibraryToBackUp.READING)
        setBackupContent(
            uiState = { SettingsUiState(appVersion = "0.1.0 (1)", isLoaded = true, libraryToBackUp = library) },
            libraryBackup = { LibraryBackupState.Idle }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY).performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("No hikes to back up yet.").assertDoesNotExist()

        library = LibraryToBackUp.UNAVAILABLE
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_RESTORE_LIBRARY).assertIsNotEnabled()
        composeRule.onNodeWithText("No hikes to back up yet.").assertDoesNotExist()
        composeRule.onNodeWithText(
            "OpenHikes couldn’t open its saved hikes, so backing up and restoring are off for now. " +
                "Your saved hikes were left untouched."
        ).assertIsDisplayed()
    }

    @Test
    fun backupSectionShowsEachOutcomeUntilDismissed() {
        var libraryBackup by mutableStateOf<LibraryBackupState>(LibraryBackupState.Idle)
        var dismissed = 0
        setBackupContent(libraryBackup = { libraryBackup }, onDismiss = { dismissed += 1 })

        libraryBackup = LibraryBackupState.Finished(
            LibraryBackupOutcome.Restored(restoredHikeCount = 3, alreadyPresentCount = 2, unreadableCount = 1)
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals("Restored 3 hikes. 2 were already on this phone. 1 couldn’t be read.")
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_RESTORE_LIBRARY).assertIsEnabled()

        libraryBackup = LibraryBackupState.Finished(LibraryBackupOutcome.BackedUp(hikeCount = 1, photoCount = 4))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals("Backed up 1 hike. Includes 4 photos.")

        libraryBackup = LibraryBackupState.Finished(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.RESTORE, LibraryBackupFailure.NOT_A_BACKUP)
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals("This file isn’t an OpenHikes library backup.")

        libraryBackup = LibraryBackupState.Finished(
            LibraryBackupOutcome.Interrupted(InterruptedBackupFile("Old.zip", isUntouchedOlderFile = true))
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals(
                "Your last library backup didn’t finish because OpenHikes was closed. OpenHikes didn’t change " +
                    "the older file you chose to replace. Back up again, and keep OpenHikes open until it’s done."
            )

        libraryBackup = LibraryBackupState.Finished(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.TOO_LARGE)
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals(
                "Your library is too large to back up in one file. " +
                    "Save individual hikes from their pages or remove hikes you don’t need, then try again."
            )

        libraryBackup = LibraryBackupState.Finished(
            LibraryBackupOutcome.Failed(
                LibraryBackupOperation.BACK_UP,
                LibraryBackupFailure.UNREADABLE_ROUTE,
                hikeTitle = "Ridge Loop"
            )
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals(
                "Couldn’t back up your library because one of your saved hikes, “Ridge Loop”, has a damaged " +
                    "route. Your saved hikes were left untouched. Save working hikes from their pages or " +
                    "remove the damaged hike, then try again."
            )

        libraryBackup = LibraryBackupState.Finished(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.RESTORE, LibraryBackupFailure.TOO_LARGE)
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals(
                "This backup exceeds OpenHikes’ restore limits. " +
                    "Keep the original file and try a smaller, compatible backup."
            )

        libraryBackup = LibraryBackupState.Finished(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.RESTORE, LibraryBackupFailure.INSUFFICIENT_SPACE)
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals("There isn’t enough room to restore this backup. Free up some space, then try again.")
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_DISMISS).performClick()
        assertThat(dismissed).isEqualTo(1)
    }

    @Test
    fun backupSectionShowsAccessibleGuidanceForIncompleteBackup() {
        var libraryBackup by mutableStateOf<LibraryBackupState>(LibraryBackupState.Idle)
        setBackupContent(libraryBackup = { libraryBackup })

        libraryBackup = LibraryBackupState.Finished(
            LibraryBackupOutcome.BackedUp(hikeCount = 3, photoCount = 1, unavailablePhotoCount = 1)
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertTextEquals(
                "Backed up 3 hikes. Includes 1 photo. " +
                    "1 photo original wasn’t on this phone or couldn’t be read. " +
                    "Their hike details and photo places were still saved. " +
                    "Before replacing this phone, check your hikes or photo library and " +
                    "keep separate copies of any photos left out."
            )

        libraryBackup = LibraryBackupState.Finished(
            LibraryBackupOutcome.BackedUp(
                hikeCount = 2,
                photoCount = 1,
                oversizedPhotoCount = 2,
                unavailablePhotoCount = 1
            )
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals(
                "Backed up 2 hikes. Includes 1 photo. " +
                    "1 photo original wasn’t on this phone or couldn’t be read. " +
                    "2 photos were too large to include. " +
                    "Their hike details and photo places were still saved. " +
                    "Before replacing this phone, check your hikes or photo library and " +
                    "keep separate copies of any photos left out."
            )
    }

    @Test
    fun backupSectionShowsAccessibleGuidanceForMissingOrInvalidRestorePhotos() {
        var libraryBackup by mutableStateOf<LibraryBackupState>(LibraryBackupState.Idle)
        setBackupContent(libraryBackup = { libraryBackup })

        libraryBackup = LibraryBackupState.Finished(
            LibraryBackupOutcome.Restored(
                restoredHikeCount = 3,
                alreadyPresentCount = 0,
                unreadableCount = 0,
                missingPhotoCount = 1
            )
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertTextEquals(
                "Restored 3 hikes. " +
                    "1 photo had no image in this backup. " +
                    "Their hike details and photo places were still saved without those image files. " +
                    "Before replacing your old phone, save copies of any missing or unreadable photos from it — " +
                    "restoring again skips hikes already on this phone unless you delete them first."
            )

        libraryBackup = LibraryBackupState.Finished(
            LibraryBackupOutcome.Restored(
                restoredHikeCount = 2,
                alreadyPresentCount = 1,
                unreadableCount = 0,
                missingPhotoCount = 1,
                invalidPhotoCount = 2
            )
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals(
                "Restored 2 hikes. 1 was already on this phone. " +
                    "1 photo had no image in this backup. " +
                    "2 photos in this backup weren’t valid images. " +
                    "Their hike details and photo places were still saved without those image files. " +
                    "Before replacing your old phone, save copies of any missing or unreadable photos from it — " +
                    "restoring again skips hikes already on this phone unless you delete them first."
            )
    }

    @Test
    @Config(qualifiers = "de")
    fun backupSectionFormatsIncompleteOutcomesInGermanLocale() {
        var libraryBackup by mutableStateOf<LibraryBackupState>(LibraryBackupState.Idle)
        setBackupContent(libraryBackup = { libraryBackup })

        libraryBackup = LibraryBackupState.Finished(
            LibraryBackupOutcome.BackedUp(hikeCount = 3, photoCount = 1, unavailablePhotoCount = 1)
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals(
                "3 Wanderungen gesichert. Enthält 1 Foto. " +
                    "1 Fotooriginal war nicht auf diesem Telefon oder konnte nicht gelesen werden. " +
                    "Ihre Wanderdetails und Foto-Orte wurden trotzdem gesichert. " +
                    "Prüfe vor dem Wechsel dieses Telefons deine Wanderungen oder deine Mediathek und " +
                    "bewahre separate Kopien aller ausgelassenen Fotos auf."
            )

        libraryBackup = LibraryBackupState.Finished(
            LibraryBackupOutcome.Restored(
                restoredHikeCount = 1,
                alreadyPresentCount = 0,
                unreadableCount = 0,
                missingPhotoCount = 1,
                invalidPhotoCount = 1
            )
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals(
                "1 Wanderung wiederhergestellt. " +
                    "1 Foto hatte in diesem Backup kein Bild. " +
                    "1 Foto in diesem Backup war kein gültiges Bild. " +
                    "Ihre Wanderdetails und Foto-Orte wurden ohne diese Bilddateien gesichert. " +
                    "Sichere vor dem Wechsel deines alten Telefons Kopien aller fehlenden oder unlesbaren " +
                    "Fotos davon – ein erneutes Wiederherstellen überspringt Wanderungen, die schon auf " +
                    "diesem Telefon sind, sofern du sie nicht vorher löschst."
            )
    }

    private fun setBackupContent(
        libraryBackup: () -> LibraryBackupState,
        uiState: () -> SettingsUiState = {
            SettingsUiState(appVersion = "0.1.0 (1)", isLoaded = true, libraryToBackUp = LibraryToBackUp.HAS_HIKES)
        },
        onBackUp: () -> Unit = {},
        onRestore: () -> Unit = {},
        onDismiss: () -> Unit = {}
    ) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsCategoryScreen(
                    category = SettingsCategory.BACKUP,
                    uiState = uiState(),
                    onBack = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {},
                    onBackUpLibrary = onBackUp,
                    onRestoreLibrary = onRestore,
                    onDismissLibraryBackupOutcome = onDismiss,
                    libraryBackup = libraryBackup
                )
            }
        }
    }
}
