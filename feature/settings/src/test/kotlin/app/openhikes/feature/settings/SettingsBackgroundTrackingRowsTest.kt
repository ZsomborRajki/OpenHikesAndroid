package app.openhikes.feature.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.BackgroundTrailTrackingStatus
import app.openhikes.core.model.UserSettings
import app.openhikes.core.ui.navigation.SettingsCategory
import app.openhikes.core.ui.testing.BackgroundTrailTrackingTestTags
import app.openhikes.core.ui.testing.NotificationsOffTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsBackgroundTrackingRowsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var changedTo: Boolean? = null
    private var openedAppSettings = 0
    private var openedNotificationSettings = 0
    private var continued = 0
    private var dismissed = 0

    @Test
    fun theSwitchStartsOffAndSaysNothingMore() {
        show(isOn = false, setting = BackgroundTrackingSetting())

        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.TOGGLE)
            .performScrollTo()
            .assertIsOff()
            .performClick()
        assertThat(changedTo).isTrue()
        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.STATUS).assertDoesNotExist()
    }

    @Test
    fun onWithoutLocationAllTheTimeItSaysWhyAndOffersAndroidsSettings() {
        show(
            isOn = true,
            setting = BackgroundTrackingSetting(status = BackgroundTrailTrackingStatus.NEEDS_LOCATION_ALL_THE_TIME)
        )

        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.TOGGLE).performScrollTo().assertIsOn()
        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.STATUS)
            .assertTextEquals("OpenHikes isn’t allowed to use your location all the time, so this can’t run.")
        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.OPEN_SETTINGS)
            .performScrollTo()
            .performClick()
        assertThat(openedAppSettings).isEqualTo(1)
    }

    @Test
    fun onWithOnlyApproximateLocationItSaysSo() {
        show(
            isOn = true,
            setting = BackgroundTrackingSetting(status = BackgroundTrailTrackingStatus.NEEDS_PRECISE_LOCATION)
        )

        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.STATUS)
            .performScrollTo()
            .assertTextEquals(
                "OpenHikes may only use your approximate location, so this can’t tell when you reach a trail."
            )
        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.OPEN_SETTINGS).assertExists()
    }

    @Test
    fun withNotificationsOffItSaysItCantRunAndOpensAndroidsNotificationSettings() {
        show(
            isOn = true,
            setting = BackgroundTrackingSetting(
                status = BackgroundTrailTrackingStatus.NEEDS_NOTIFICATIONS,
                watchedTrailTitle = "Ridge Walk"
            )
        )

        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.STATUS)
            .performScrollTo()
            .assertTextEquals("OpenHikes isn’t allowed to show notifications, so this can’t run.")
        composeRule.onNodeWithText("Watching for Ridge Walk").assertDoesNotExist()
        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.OPEN_SETTINGS)
            .performScrollTo()
            .performClick()
        assertThat(openedNotificationSettings).isEqualTo(1)
        assertThat(openedAppSettings).isEqualTo(0)
    }

    @Test
    fun withBatteryUseRestrictedItWarnsInsteadOfClaimingToWatch() {
        show(
            isOn = true,
            setting = BackgroundTrackingSetting(
                status = BackgroundTrailTrackingStatus.BATTERY_RESTRICTED,
                watchedTrailTitle = "Ridge Walk"
            )
        )

        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.STATUS)
            .performScrollTo()
            .assertTextEquals(
                "Battery use for OpenHikes is restricted, so this may not work while OpenHikes is closed."
            )
        composeRule.onNodeWithText("Watching for Ridge Walk").assertDoesNotExist()
        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.OPEN_SETTINGS)
            .performScrollTo()
            .performClick()
        assertThat(openedAppSettings).isEqualTo(1)
    }

    @Test
    fun whileWatchingItNamesTheTrailAndOffersNoSettings() {
        show(
            isOn = true,
            setting = BackgroundTrackingSetting(
                status = BackgroundTrailTrackingStatus.WATCHING,
                watchedTrailTitle = "Ridge Walk"
            )
        )

        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.STATUS)
            .performScrollTo()
            .assertTextEquals("Watching for Ridge Walk")
        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.OPEN_SETTINGS).assertDoesNotExist()
    }

    @Test
    fun theExplanationNamesLocationTheClosedAppAndAndroidsOwnChoice() {
        show(isOn = false, setting = BackgroundTrackingSetting(showsDisclosure = true))

        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.DISCLOSURE).assertIsDisplayed()
        composeRule.onNodeWithText("Use Your Location When the App Is Closed?").assertIsDisplayed()
        composeRule.onNodeWithText(
            "OpenHikes collects location data to notice when you reach the trail you last opened and to start " +
                "following it once you set off, even when the app is closed or not in use. " +
                "The locations it checks stay on this phone: they’re never saved with a hike and never sent " +
                "anywhere.\n\nIf you’d rather not, you can still start following a trail yourself, just as you " +
                "do now. You can change this anytime in Settings."
        ).assertIsDisplayed()
        composeRule.onNodeWithText(
            "To turn it on, allow location and notifications when Android asks, " +
                "then choose “Allow all the time” in the settings it opens."
        ).assertIsDisplayed()

        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.DISCLOSURE_NOT_NOW).performClick()
        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.DISCLOSURE_CONTINUE).performClick()
        assertThat(dismissed).isEqualTo(1)
        assertThat(continued).isEqualTo(1)
    }

    @Test
    fun withNotificationsOffAHikesRowSaysWhyNoneShowsAndOpensAndroidsNotificationSettings() {
        show(isOn = false, setting = BackgroundTrackingSetting(notificationsAllowed = false))

        composeRule.onNodeWithTag(NotificationsOffTestTags.WARNING)
            .performScrollTo()
            .assertTextEquals(
                "Android isn’t letting OpenHikes show all its notifications, so you may miss a hike’s progress or " +
                    "reminders. Hikes still run as usual."
            )
        composeRule.onNodeWithTag(NotificationsOffTestTags.OPEN_SETTINGS)
            .performScrollTo()
            .performClick()
        assertThat(openedNotificationSettings).isEqualTo(1)
        composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.STATUS).assertDoesNotExist()
    }

    @Test
    fun withNotificationsAllowedNoWarningShows() {
        show(isOn = false, setting = BackgroundTrackingSetting())

        composeRule.onNodeWithTag(NotificationsOffTestTags.WARNING).assertDoesNotExist()
    }

    private fun show(isOn: Boolean, setting: BackgroundTrackingSetting) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsCategoryScreen(
                    category = SettingsCategory.NOTIFICATIONS,
                    uiState = SettingsUiState(
                        settings = UserSettings(backgroundTrailTrackingEnabled = isOn),
                        appVersion = "0.1.0 (1)",
                        isLoaded = true,
                        backgroundTracking = setting
                    ),
                    onBack = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {},
                    backgroundTracking = BackgroundTrackingActions(
                        optionLabel = "Allow all the time",
                        onChange = { changedTo = it },
                        onDisclosureContinue = { continued += 1 },
                        onDisclosureDismiss = { dismissed += 1 },
                        onOpenAppSettings = { openedAppSettings += 1 },
                        onOpenNotificationSettings = { openedNotificationSettings += 1 }
                    )
                )
            }
        }
    }
}
