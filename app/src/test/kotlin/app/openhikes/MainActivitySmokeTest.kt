package app.openhikes

import android.content.pm.ApplicationInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.testing.android.FakeDriveSync
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class MainActivitySmokeTest {
    @Inject
    lateinit var drive: FakeDriveSync

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun launchesMapFirstShellInPortraitWithSearchSettingsAndAttribution() {
        composeRule.onNodeWithTag(OpenHikesTestTags.APP_ROOT).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAP).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).assertIsDisplayed()
    }

    @Test
    fun coldAndWarmLaunchesRequestSilentSyncAndOnlyBackupCanAskForAnAccount() {
        assertThat(drive.launches).isEqualTo(1)
        assertThat(drive.departures).isEqualTo(0)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertThat(drive.departures).isEqualTo(1)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertThat(drive.launches).isEqualTo(2)
        assertThat(drive.connects).isEqualTo(0)
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACKUP).performScrollTo().performClick()
        composeRule.onNodeWithTag(LibraryStorageTestTags.CONNECT_DRIVE).assertIsDisplayed().performClick()
        assertThat(drive.connects).isEqualTo(1)
    }

    @Test
    fun everySettingsPageFitsInThePhoneMenuAndBackReturnsToIt() {
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
        val pages = listOf(
            OpenHikesTestTags.SETTINGS_HIKING to OpenHikesTestTags.AUTO_PAUSE_TOGGLE,
            OpenHikesTestTags.SETTINGS_NOTIFICATIONS to OpenHikesTestTags.HIKE_REMINDERS_TOGGLE,
            OpenHikesTestTags.SETTINGS_HEALTH_PHOTOS to OpenHikesTestTags.SAVES_HIKES_TO_HEALTH_CONNECT_TOGGLE,
            OpenHikesTestTags.SETTINGS_OFFLINE_MAPS to OpenHikesTestTags.OFFLINE_MAPS_BACK,
            OpenHikesTestTags.SETTINGS_STORAGE to OpenHikesTestTags.SETTINGS_STORAGE_OFFLINE_MAPS,
            OpenHikesTestTags.SETTINGS_BACKUP to OpenHikesTestTags.SETTINGS_RESTORE_LIBRARY,
            OpenHikesTestTags.SETTINGS_ABOUT to OpenHikesTestTags.PRIVACY_POLICY_LINK
        )
        for ((row, control) in pages) {
            composeRule.onNodeWithTag(control).assertDoesNotExist()
            composeRule.onNodeWithTag(row).assertIsDisplayed().performClick()
            composeRule.onNodeWithTag(control).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLOSE).assertDoesNotExist()
            val back = if (row == OpenHikesTestTags.SETTINGS_OFFLINE_MAPS) {
                OpenHikesTestTags.OFFLINE_MAPS_BACK
            } else {
                OpenHikesTestTags.SETTINGS_BACK
            }
            composeRule.onNodeWithTag(back).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).assertIsDisplayed()
        }
    }

    @Test
    fun settingsChangesPersistAcrossCloseAndReopenAndLegalLinksRemainReachable() {
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN))

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_HIKING).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.KEEP_SCREEN_AWAKE_TOGGLE).performScrollTo().performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.KEEP_SCREEN_AWAKE_TOGGLE) and isOn())

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_HEALTH_PHOTOS).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE)
            .performScrollTo()
            .performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE) and isOn())

        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_ABOUT).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PRIVACY_POLICY_LINK).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.TERMS_LINK).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SUPPORT_LINK).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLOSE).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH))

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN))

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_HIKING).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.KEEP_SCREEN_AWAKE_TOGGLE).assertIsOn()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_HEALTH_PHOTOS).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE)
            .performScrollTo()
            .assertIsOn()
    }

    @Test
    fun manifestDisablesAutomaticBackup() {
        val app = ApplicationProvider.getApplicationContext<JourneyApplication_Application>()
        val allowBackupFlag = app.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP
        assertThat(allowBackupFlag).isEqualTo(0)
    }
}
