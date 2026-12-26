package app.openhikes.feature.settings

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupState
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
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.navigation.SettingsCategory
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.Locale
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The menu shows little of what Settings knows, so a change leaves alone the rows that do not show it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class SettingsMenuRunsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val backup = FakeLibraryBackupRepository()
    private val watch = ComposableRunWatch.open(PACKAGE)

    private val defaultLocale = Locale.getDefault()

    @After
    fun tearDown() {
        watch.close()
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun aBackupGettingFurtherLeavesTheMenuAndItsOtherRowsAlone() {
        val viewModel = backingUpViewModel()
        show("SettingsRoute", "SettingsScreen", "SettingsPage", "MenuRow") {
            SettingsRoute(onClose = {}, onOpenCategory = {}, onOpenOfflineMaps = {}, viewModel = viewModel)
        }

        val runs = bodiesRunBy { backup.report(completedHikes = 2, totalHikes = 5) }

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACKUP).assert(hasText("Backing up 2 of 5 hikes…"))
        assertThat(runs).containsNoneOf("SettingsRoute", "SettingsScreen", "SettingsPage")
        assertWithMessage("rows that ran").that(runs.count { it == "MenuRow" }).isAtMost(1)
    }

    @Test
    fun aBackupGettingFurtherLeavesTheBackupPageItselfAlone() {
        val viewModel = backingUpViewModel()
        show("SettingsCategoryRoute", "SettingsCategoryScreen", "SettingsPage") {
            SettingsCategoryRoute(SettingsCategory.BACKUP, onBack = {}, viewModel = viewModel)
        }

        val runs = bodiesRunBy { backup.report(completedHikes = 2, totalHikes = 5) }

        composeRule.onNodeWithText("Backing up 2 of 5 hikes…").assertIsDisplayed()
        assertThat(runs).containsNoneOf("SettingsCategoryRoute", "SettingsCategoryScreen", "SettingsPage")
    }

    @Test
    fun aSettingsUpdateRunsNoRowButTheOneThatShowsIt() {
        var uiState by mutableStateOf(SettingsUiState())
        show("MenuRow") { Menu(uiState) }

        val unseen = bodiesRunBy { uiState = uiState.copy(photoStorageBytes = 5_000_000L) }
        assertThat(unseen).doesNotContain("MenuRow")

        val offlineMaps = bodiesRunBy { uiState = uiState.copy(offlineInstalledBytes = 500_000_000L) }
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_OFFLINE_MAPS).assert(hasText("500 MB"))
        assertWithMessage("rows that ran").that(offlineMaps.count { it == "MenuRow" }).isAtMost(1)
    }

    @Test
    fun everyRowFollowsTheLanguageWhileTheMenuIsOpen() {
        var context by mutableStateOf(inLanguage("en-US"))
        show("MenuRow") {
            CompositionLocalProvider(
                LocalContext provides context,
                LocalResources provides context.resources,
                LocalConfiguration provides context.resources.configuration
            ) {
                Menu(SettingsUiState(offlineInstalledBytes = 1_500_000_000L), backingUp = true)
            }
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_OFFLINE_MAPS).assert(hasText("1.50 GB"))

        val german = inLanguage("de-DE")
        // As Android does before it hands the app its new configuration.
        Locale.setDefault(Locale.GERMANY)
        context = german

        val summaries = listOf(
            OpenHikesTestTags.SETTINGS_HIKING to german.getString(R.string.settings_hiking_summary),
            OpenHikesTestTags.SETTINGS_NOTIFICATIONS to german.getString(R.string.settings_notifications_summary),
            OpenHikesTestTags.SETTINGS_HEALTH_PHOTOS to german.getString(R.string.settings_health_photos_summary),
            OpenHikesTestTags.SETTINGS_OFFLINE_MAPS to "1,50 GB",
            OpenHikesTestTags.SETTINGS_STORAGE to german.getString(R.string.settings_storage_summary),
            OpenHikesTestTags.SETTINGS_BACKUP to
                german.resources.getQuantityString(R.plurals.settings_backup_progress, 5, 1, 5),
            OpenHikesTestTags.SETTINGS_ABOUT to german.getString(R.string.settings_about_summary)
        )
        for ((tag, summary) in summaries) composeRule.onNodeWithTag(tag).assert(hasText(summary))
    }

    @Composable
    private fun Menu(uiState: SettingsUiState, backingUp: Boolean = false) {
        SettingsScreen(
            uiState = uiState,
            onClose = {},
            onOpenCategory = {},
            onOpenOfflineMaps = {},
            libraryBackup = {
                if (backingUp) {
                    LibraryBackupState.Running(LibraryBackupOperation.BACK_UP, completedHikes = 1, totalHikes = 5)
                } else {
                    LibraryBackupState.Idle
                }
            }
        )
    }

    /** Shows [content], and holds that the watch sees each of [watched] run: one it does not see proves nothing. */
    private fun show(vararg watched: String, content: @Composable () -> Unit) {
        composeRule.setContent { OpenHikesTheme(dynamicColor = false, content = content) }
        composeRule.waitForIdle()
        assertThat(bodies(watch.runs)).containsAtLeastElementsIn(watched)
    }

    private fun bodiesRunBy(change: () -> Unit): List<String> {
        val before = watch.runs.size
        composeRule.runOnIdle(change)
        composeRule.waitForIdle()
        return bodies(watch.runs.drop(before))
    }

    /** The functions whose own body is among [runs], without the lambdas inside them. */
    private fun bodies(runs: List<String>): List<String> =
        runs.map { it.removePrefix(PACKAGE).substringBefore(" (") }.filterNot { '.' in it }

    private fun backingUpViewModel(): SettingsViewModel {
        backup.startBackup("content://picked/backup.zip")
        backup.report(completedHikes = 1, totalHikes = 5)
        return SettingsViewModel(
            userSettingsRepository = FakeUserSettingsRepository(),
            offlineCountryRepository = FakeOfflineCountryRepository(),
            hikeRepository = FakeHikeRepository(),
            libraryBackupRepository = backup,
            driveSync = FakeDriveSync(),
            mapCacheRepository = FakeMapCacheRepository(),
            appBuildInfo = AppBuildInfo(versionName = "0.1.0", versionCode = 1),
            healthConnectGateway = FakeHealthConnectGateway(),
            motionSensorAccess = FakeMotionSensorAccess(),
            backgroundTrailTracking = FakeBackgroundTrailTracking(),
            keptTileStore = FakeKeptTileStore(),
            trailWalkController = FakeTrailWalkController()
        )
    }

    private fun inLanguage(tag: String): Context {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
        )
    }

    private companion object {
        const val PACKAGE = "app.openhikes.feature.settings."
    }
}
