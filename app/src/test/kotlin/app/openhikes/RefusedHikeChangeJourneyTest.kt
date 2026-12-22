package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.RouteTint
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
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

/**
 * A hike's color, name and deletion while the library's own database refuses to write them, as on a
 * full disk: the screen the hiker is on says so and stays open, the hike stays on the map as it was,
 * and the same change goes through once there is room.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class RefusedHikeChangeJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var database: OpenHikesDatabase

    private val renderer get() = trailMapRenderer as FakeTrailMapRenderer
    private val detailList get() = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun aRefusedColorIsSaidAndTheLineKeepsItsOwn() = onTheSeededHike {
        val tint = shownTint()
        val picked = RouteTint.palette.first { it != tint }
        detailList.performScrollToKey("on_map")
        composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_STYLE_ROW).performScrollTo().performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.ROUTE_STYLE_SCREEN))
        refuseHikeWrites()

        composeRule.onNodeWithTag(OpenHikesTestTags.routeColorSwatch(picked)).performClick()

        waitUntilSaid(SAVE_FAILED)
        assertThat(shownTint()).isEqualTo(tint)

        allowHikeWrites()
        composeRule.onNodeWithTag(OpenHikesTestTags.routeColorSwatch(picked)).performClick()
        composeRule.waitUntilMainLooperShows { shownTint() == picked }
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_ACTION_ERROR))
    }

    @Test
    fun aRefusedNameIsSaidAndCanBeSavedAgain() = onTheSeededHike {
        composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
        composeRule.waitForIdle()
        detailList.performScrollToKey("closing_actions")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_RENAME_BUTTON).performScrollTo().performClick()
        detailList.performScrollToKey("header")
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_TITLE_FIELD), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_TITLE_FIELD).performTextReplacement(NEW_NAME)
        refuseHikeWrites()

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_RENAME_SAVE_BUTTON).performClick()

        waitUntilSaid(SAVE_FAILED)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_TITLE_FIELD).assertExists()

        allowHikeWrites()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_RENAME_SAVE_BUTTON).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_TITLE_FIELD), JOURNEY_WAIT_MILLIS)
        composeRule.waitUntilAtLeastOneExists(hasText(NEW_NAME), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ACTION_ERROR).assertDoesNotExist()
    }

    @Test
    fun aRefusedDeletionIsSaidAndTheHikeStaysOpenAndSelectedOnTheMap() = onTheSeededHike {
        refuseHikeWrites()

        confirmDeletion()

        waitUntilSaid(DELETE_FAILED)
        detailList.assertIsDisplayed()
        assertThat(renderer.lastOverlayState.value?.routes?.single()?.isSelected).isTrue()

        allowHikeWrites()
        confirmDeletion()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), JOURNEY_WAIT_MILLIS)
        detailList.assertDoesNotExist()
        composeRule.waitUntilMainLooperShows { renderer.lastOverlayState.value?.routes?.isEmpty() == true }
    }

    private fun onTheSeededHike(journey: () -> Unit) {
        val intent = Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        }
        ActivityScenario.launch<MainActivity>(intent).use {
            composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilMainLooperShows {
                renderer.lastOverlayState.value?.routes?.singleOrNull()?.isSelected == true
            }
            journey()
        }
    }

    private fun confirmDeletion() {
        detailList.performScrollToKey("closing_actions")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DELETE_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DELETE_CONFIRM_BUTTON).performClick()
    }

    private fun waitUntilSaid(message: String) = composeRule.waitUntilAtLeastOneExists(
        hasText(message) and hasAnyAncestor(hasTestTag(OpenHikesTestTags.HIKE_ACTION_ERROR)),
        JOURNEY_WAIT_MILLIS
    )

    private fun shownTint(): String? = renderer.lastOverlayState.value?.routes?.single()?.tintHex

    /** Refuses a write as a full disk does: with an `SQLException` out of the statement. */
    private fun refuseHikeWrites() = HIKE_WRITES.forEach { write ->
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse_$write BEFORE $write ON hikes " +
                "BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END"
        )
    }

    private fun allowHikeWrites() = HIKE_WRITES.forEach { write ->
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER refuse_$write")
    }

    private companion object {
        val HIKE_WRITES = listOf("UPDATE", "DELETE")
        const val NEW_NAME = "Morning Thumsee"
        const val SAVE_FAILED = "Couldn’t save your changes. Please try again."
        const val DELETE_FAILED = "Couldn’t delete this hike. Please try again."
    }
}
