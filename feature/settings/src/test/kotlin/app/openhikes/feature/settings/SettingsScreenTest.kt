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
import androidx.compose.ui.test.performScrollToKey
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationCredit
import app.openhikes.core.model.LegalLinks
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.RetainedLibraryState
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.android.FakeBackgroundTrailTracking
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeLibraryBackupRepository
import app.openhikes.core.testing.android.FakeMapCacheRepository
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.BackgroundTrailTrackingTestTags
import app.openhikes.core.ui.testing.LibraryStorageTestTags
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
        var commonsPhotosChanged: Boolean? = null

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
                    onOpenUrl = {},
                    onCommonsPhotosChange = { commonsPhotosChanged = it }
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

        // On until the hiker turns it off.
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMONS_PHOTOS_TOGGLE)
            .performScrollTo()
            .assertIsOn()
            .performClick()
        assertThat(commonsPhotosChanged).isFalse()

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
            BackgroundTrailTrackingTestTags.TOGGLE,
            OpenHikesTestTags.LIVE_UPDATES_TOGGLE,
            OpenHikesTestTags.KEEP_SCREEN_AWAKE_TOGGLE,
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
        composeRule.onNodeWithTag(OpenHikesTestTags.SUPPORT_LINK).performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals("Support, Opens in browser")
            .performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PROJECT_GITHUB_LINK).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CREDIT_LINK).performScrollTo().performClick()
        composeRule.onNodeWithText(ElevationCredit.NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.APP_VERSION_ROW).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("0.1.0 (1)").assertIsDisplayed()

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
            libraryBackupRepository = FakeLibraryBackupRepository(),
            mapCacheRepository = FakeMapCacheRepository(),
            appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
            healthConnectGateway = FakeHealthConnectGateway(),
            motionSensorAccess = FakeMotionSensorAccess(),
            backgroundTrailTracking = FakeBackgroundTrailTracking(),
            keptTileStore = FakeKeptTileStore()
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

    @Test
    fun backupSectionStartsBothPickersAndLocksThemWhileAnOperationRuns() {
        var uiState by mutableStateOf(SettingsUiState(appVersion = "0.1.0 (1)", isLoaded = true, hasHikes = false))
        var backUpClicks = 0
        var restoreClicks = 0
        setBackupContent(uiState = { uiState }, onBackUp = { backUpClicks += 1 }, onRestore = { restoreClicks += 1 })

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("backup")
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY).performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("No hikes to back up yet.").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_RESTORE_LIBRARY).assertIsEnabled().performClick()
        assertThat(restoreClicks).isEqualTo(1)

        uiState = uiState.copy(hasHikes = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY).assertIsEnabled().performClick()
        assertThat(backUpClicks).isEqualTo(1)

        uiState = uiState.copy(
            libraryBackup = LibraryBackupState.Running(
                LibraryBackupOperation.BACK_UP,
                completedHikes = 2,
                totalHikes = 5
            )
        )
        composeRule.onNodeWithText("Backing up 2 of 5 hikes…").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_PROGRESS).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_RESTORE_LIBRARY).assertIsNotEnabled()
    }

    @Test
    fun backupSectionShowsEachOutcomeUntilDismissed() {
        var uiState by mutableStateOf(SettingsUiState(appVersion = "0.1.0 (1)", isLoaded = true, hasHikes = true))
        var dismissed = 0
        setBackupContent(uiState = { uiState }, onDismiss = { dismissed += 1 })
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("backup")

        uiState = uiState.copy(
            libraryBackup = LibraryBackupState.Finished(
                LibraryBackupOutcome.Restored(restoredHikeCount = 3, alreadyPresentCount = 2, unreadableCount = 1)
            )
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals("Restored 3 hikes. 2 were already on this phone. 1 couldn’t be read.")
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_RESTORE_LIBRARY).assertIsEnabled()

        uiState = uiState.copy(
            libraryBackup = LibraryBackupState.Finished(LibraryBackupOutcome.BackedUp(hikeCount = 1, photoCount = 4))
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals("Backed up 1 hike. Includes 4 photos.")

        uiState = uiState.copy(
            libraryBackup = LibraryBackupState.Finished(
                LibraryBackupOutcome.Failed(LibraryBackupOperation.RESTORE, LibraryBackupFailure.NOT_A_BACKUP)
            )
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals("This file isn’t an OpenHikes library backup.")

        uiState = uiState.copy(
            libraryBackup = LibraryBackupState.Finished(
                LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.TOO_LARGE)
            )
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals(
                "Your library is too large to back up in one file. " +
                    "Save individual hikes from their pages or remove hikes you don’t need, then try again."
            )

        uiState = uiState.copy(
            libraryBackup = LibraryBackupState.Finished(
                LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.UNREADABLE_ROUTE)
            )
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals(
                "Couldn’t back up your library because one of your saved hikes has a damaged route. " +
                    "Your saved hikes were left untouched. Save working hikes from their pages or " +
                    "remove the damaged hike, then try again."
            )

        uiState = uiState.copy(
            libraryBackup = LibraryBackupState.Finished(
                LibraryBackupOutcome.Failed(LibraryBackupOperation.RESTORE, LibraryBackupFailure.TOO_LARGE)
            )
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals("This backup is too large to restore. Free up some space, then try again.")
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_DISMISS).performClick()
        assertThat(dismissed).isEqualTo(1)
    }

    @Test
    fun backupSectionShowsAccessibleGuidanceForIncompleteBackup() {
        var uiState by mutableStateOf(SettingsUiState(appVersion = "0.1.0 (1)", isLoaded = true, hasHikes = true))
        setBackupContent(uiState = { uiState })
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("backup")

        uiState = uiState.copy(
            libraryBackup = LibraryBackupState.Finished(
                LibraryBackupOutcome.BackedUp(hikeCount = 3, photoCount = 1, unavailablePhotoCount = 1)
            )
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

        uiState = uiState.copy(
            libraryBackup = LibraryBackupState.Finished(
                LibraryBackupOutcome.BackedUp(
                    hikeCount = 2,
                    photoCount = 1,
                    oversizedPhotoCount = 2,
                    unavailablePhotoCount = 1
                )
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
        var uiState by mutableStateOf(SettingsUiState(appVersion = "0.1.0 (1)", isLoaded = true, hasHikes = true))
        setBackupContent(uiState = { uiState })
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("backup")

        uiState = uiState.copy(
            libraryBackup = LibraryBackupState.Finished(
                LibraryBackupOutcome.Restored(
                    restoredHikeCount = 3,
                    alreadyPresentCount = 0,
                    unreadableCount = 0,
                    missingPhotoCount = 1
                )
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

        uiState = uiState.copy(
            libraryBackup = LibraryBackupState.Finished(
                LibraryBackupOutcome.Restored(
                    restoredHikeCount = 2,
                    alreadyPresentCount = 1,
                    unreadableCount = 0,
                    missingPhotoCount = 1,
                    invalidPhotoCount = 2
                )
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
        var uiState by mutableStateOf(SettingsUiState(appVersion = "0.1.0 (1)", isLoaded = true, hasHikes = true))
        setBackupContent(uiState = { uiState })
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("backup")

        uiState = uiState.copy(
            libraryBackup = LibraryBackupState.Finished(
                LibraryBackupOutcome.BackedUp(hikeCount = 3, photoCount = 1, unavailablePhotoCount = 1)
            )
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
            .assertTextEquals(
                "3 Wanderungen gesichert. Enthält 1 Foto. " +
                    "1 Fotooriginal war nicht auf diesem Telefon oder konnte nicht gelesen werden. " +
                    "Ihre Wanderdetails und Foto-Orte wurden trotzdem gesichert. " +
                    "Prüfe vor dem Wechsel dieses Telefons deine Wanderungen oder deine Mediathek und " +
                    "bewahre separate Kopien aller ausgelassenen Fotos auf."
            )

        uiState = uiState.copy(
            libraryBackup = LibraryBackupState.Finished(
                LibraryBackupOutcome.Restored(
                    restoredHikeCount = 1,
                    alreadyPresentCount = 0,
                    unreadableCount = 0,
                    missingPhotoCount = 1,
                    invalidPhotoCount = 1
                )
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

    @Test
    fun removingOriginalLibraryFilesRequiresConfirmation() {
        var uiState by mutableStateOf(SettingsUiState(appVersion = "0.1.0 (1)", isLoaded = true))
        var deletes = 0
        setBackupContent(uiState = { uiState }, onDeleteRetainedLibrary = {
            deletes += 1
            uiState = uiState.copy(retainedLibrary = RetainedLibraryState())
        })
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("backup")
        composeRule.onNodeWithTag(LibraryStorageTestTags.REMOVE_RETAINED_LIBRARY).assertDoesNotExist()
        uiState = uiState.copy(retainedLibrary = RetainedLibraryState(hasFiles = true))

        composeRule.onNodeWithTag(LibraryStorageTestTags.REMOVE_RETAINED_LIBRARY).performScrollTo().performClick()
        composeRule.onNodeWithText("Cancel").performClick()
        assertThat(deletes).isEqualTo(0)

        composeRule.onNodeWithTag(LibraryStorageTestTags.REMOVE_RETAINED_LIBRARY).performClick()
        composeRule.onNodeWithTag(LibraryStorageTestTags.CONFIRM_REMOVE_RETAINED_LIBRARY).performClick()
        assertThat(deletes).isEqualTo(1)
        composeRule.onNodeWithTag(LibraryStorageTestTags.REMOVE_RETAINED_LIBRARY).assertDoesNotExist()
    }

    private fun setBackupContent(
        uiState: () -> SettingsUiState,
        onBackUp: () -> Unit = {},
        onRestore: () -> Unit = {},
        onDismiss: () -> Unit = {},
        onDeleteRetainedLibrary: () -> Unit = {}
    ) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsScreen(
                    uiState = uiState(),
                    onClose = {},
                    onDistanceUnitChange = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {},
                    onBackUpLibrary = onBackUp,
                    onRestoreLibrary = onRestore,
                    onDismissLibraryBackupOutcome = onDismiss,
                    onDeleteRetainedLibrary = onDeleteRetainedLibrary
                )
            }
        }
    }
}
