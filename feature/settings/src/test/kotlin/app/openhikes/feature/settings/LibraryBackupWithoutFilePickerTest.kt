package app.openhikes.feature.settings

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LibraryBackupOutcome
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
import app.openhikes.core.testing.android.LiveRegionReadings
import app.openhikes.core.ui.navigation.SettingsCategory
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** *Back Up* and *Restore* on a phone where no app opens Android’s file picker. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class LibraryBackupWithoutFilePickerTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val phone = shadowOf(ApplicationProvider.getApplicationContext<Application>())
    private val backup = FakeLibraryBackupRepository()

    @Test
    fun eachTapSaysWhatWasNotDone() {
        phone.checkActivities(true)
        val readings = LiveRegionReadings(composeRule)
        show()
        assertThat(readings.next()).isEmpty()

        tap(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY)
        message().assertIsDisplayed().assertTextEquals(NOT_BACKED_UP)
        assertThat(readings.next()).containsExactly(NOT_BACKED_UP)

        tap(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY)
        assertThat(readings.next()).containsExactly(NOT_BACKED_UP)

        tap(OpenHikesTestTags.SETTINGS_RESTORE_LIBRARY)
        message().assertIsDisplayed().assertTextEquals(NOT_RESTORED)
        assertThat(readings.next()).containsExactly(NOT_RESTORED)

        tap(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_DISMISS)
        message().assertDoesNotExist()
    }

    @Test
    fun onceThePickerIsBackTheSameRowsWorkAndTheMessageGoes() {
        phone.checkActivities(true)
        show()
        tap(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY)
        message().assertTextEquals(NOT_BACKED_UP)

        phone.checkActivities(false)
        composeRule.waitForIdle()
        // The tap that failed is over: nothing of it is asked for later.
        assertThat(shadowOf(composeRule.activity).nextStartedActivityForResult).isNull()

        tap(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY)
        answerPicker(Intent.ACTION_CREATE_DOCUMENT, picked = null)
        message().assertDoesNotExist()
        assertThat(backup.backupUris).isEmpty()

        tap(OpenHikesTestTags.SETTINGS_RESTORE_LIBRARY)
        answerPicker(Intent.ACTION_OPEN_DOCUMENT, picked = BACKUP)
        assertThat(backup.restoreUris).containsExactly(BACKUP)
    }

    /** What became of the last backup or restore stays on record until the hiker has dismissed it. */
    @Test
    fun anEarlierOutcomeIsStillThereOnceTheMessageIsDismissed() {
        phone.checkActivities(true)
        backup.finish(
            LibraryBackupOutcome.Restored(restoredHikeCount = 2, alreadyPresentCount = 0, unreadableCount = 0)
        )
        show()
        message().assertTextEquals(RESTORED)

        tap(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY)
        message().assertTextEquals(NOT_BACKED_UP)

        tap(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_DISMISS)
        message().assertTextEquals(RESTORED)

        tap(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_DISMISS)
        message().assertDoesNotExist()
    }

    private fun message() = composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)

    private fun tap(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitForIdle()
    }

    private fun answerPicker(action: String, picked: String?) {
        val activity = shadowOf(composeRule.activity)
        val asked = checkNotNull(activity.nextStartedActivityForResult).intent
        assertThat(asked.action).isEqualTo(action)
        assertThat(activity.nextStartedActivityForResult).isNull()
        val result = if (picked == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
        composeRule.runOnUiThread {
            activity.receiveResult(asked, result, picked?.let { Intent().setData(Uri.parse(it)) })
        }
        composeRule.waitForIdle()
    }

    private fun show() {
        val hike = Hike(id = HikeId("ridge"), title = "Ridge", distanceMeters = 1_000.0, dateEpochMillis = 0L)
        val viewModel = SettingsViewModel(
            userSettingsRepository = FakeUserSettingsRepository(),
            offlineCountryRepository = FakeOfflineCountryRepository(),
            hikeRepository = FakeHikeRepository(listOf(hike)),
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
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsCategoryRoute(SettingsCategory.BACKUP, onBack = {}, viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val BACKUP = "content://files/library.zip"
        const val NO_PICKER = "Couldn’t open the file picker. It may be turned off on this phone."
        const val NOT_BACKED_UP = "$NO_PICKER Nothing was backed up."
        const val NOT_RESTORED = "$NO_PICKER Nothing was restored."
        const val RESTORED = "Restored 2 hikes."
    }
}
