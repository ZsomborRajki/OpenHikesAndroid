package app.openhikes

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** A hiker leaves the app in the middle of editing a place, Android ends it, and they come back to it. */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class PlaceEditRestorationJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun afterTheSystemEndsTheAppTheEditIsOpenAsTypedUntilItIsSaved() {
        val first = Robolectric.buildActivity(MainActivity::class.java, launchIntent()).setup()
        openBoathouse()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_EDIT).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NAME_FIELD).performTextReplacement(NEW_NAME)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NOTE_FIELD).performTextReplacement(NEW_NOTE)

        val second = first.endAppAndReturn()
        awaitTag(OpenHikesTestTags.HIKE_PLACE_NAME_FIELD)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NAME_FIELD).assertTextContains(NEW_NAME)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NOTE_FIELD).assertTextContains(NEW_NOTE)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_SAVE).performClick()
        awaitTitle(NEW_NAME)

        // Saved, the edit is over for the next time too.
        second.endAppAndReturn().use {
            awaitTitle(NEW_NAME)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NAME_FIELD).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_NOTE).assertTextContains(NEW_NOTE)
        }
    }

    private fun ActivityController<MainActivity>.endAppAndReturn(): ActivityController<MainActivity> {
        val saved = Bundle()
        pause().stop().saveInstanceState(saved).destroy()
        return Robolectric.buildActivity(MainActivity::class.java, launchIntent()).setup(saved)
    }

    private fun openBoathouse() {
        composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_PLACES_TITLE), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_PLACES_TITLE).performClick()
        awaitTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("places")
        composeRule.onNodeWithText("Boathouse").performClick()
        awaitTag(OpenHikesTestTags.HIKE_PLACE_EDIT)
    }

    private fun awaitTag(tag: String) = composeRule.waitUntilExactlyOneExists(hasTestTag(tag), JOURNEY_WAIT_MILLIS)

    private fun awaitTitle(name: String) = composeRule.waitUntilExactlyOneExists(
        hasTestTag(OpenHikesTestTags.HIKE_PLACE_TITLE) and hasText(name),
        JOURNEY_WAIT_MILLIS
    )

    private fun launchIntent() =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_PLACES_NAME)
        }

    private companion object {
        const val NEW_NAME = "North Boathouse"
        const val NEW_NOTE = "Closed in winter"
    }
}
