package app.openhikes

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.HapticFeedbackConstants
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkCoverage
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.testing.isAtEnd
import app.openhikes.testing.lastWindowHaptic
import app.openhikes.testing.scrollToEnd
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.time.Duration
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The library's *History* end to end: the switch turns My Hikes into the hiker's activities, a
 * walk's row opens its summary, and Back comes home to the History where the hiker left it, which
 * a rotation into the side panel keeps as well, and so does coming back after the system ended the
 * app in the background.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class LibraryHistoryJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var clock: OpenHikesClock

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setQualifiers("w411dp-h891dp-port")
    }

    @Test
    fun aWalksRowOpensItsSummaryAndBackKeepsTheHistoryWhereItWasLeft() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            composeRule.waitUntilAtLeastOneExists(hasText("Gotzenalm"), timeoutMillis = JOURNEY_WAIT_MILLIS)
            val trail = walkTrailManyTimes(title = "Gotzenalm")
            composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
            composeRule.waitForIdle()

            val history = composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON)
            history.assertIsOff().performClick()
            assertThat(history.lastWindowHaptic()).isEqualTo(HapticFeedbackConstants.TOGGLE_ON)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.libraryHistoryRow(walkKey(WALK_COUNT.toInt() - 1))),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON).assertIsOn()
            // The trail's line is the hike's list; the History is each time it was walked.
            composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(trail.id.value)).assertDoesNotExist()

            // The oldest walk, with the list scrolled to its very end: the sheet grows as the
            // summary opens, and the list must come back where it was, not pulled back to fill it.
            val list = composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LIST)
            list.scrollToEnd()
            assertThat(list.isAtEnd()).isTrue()
            val row = composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow(walkKey(OLDEST_WALK)))
            row.assertIsDisplayed()
            val offsetBefore = rowOffsetInList(walkKey(OLDEST_WALK))
            row.performClick()

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WALK_SUMMARY_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SUMMARY_BACK).performClick()

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.libraryHistoryRow(walkKey(OLDEST_WALK))),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON).assertIsOn()
            composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow(walkKey(OLDEST_WALK))).assertIsDisplayed()
            assertThat(rowOffsetInList(walkKey(OLDEST_WALK))).isWithin(1f).of(offsetBefore)
            assertThat(composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LIST).isAtEnd()).isTrue()

            // A landscape phone docks the same screen beside the map: the History stays on.
            RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.LIBRARY_HISTORY_LIST),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            assertThat(history.lastWindowHaptic()).isEqualTo(HapticFeedbackConstants.NO_HAPTICS)
            history.assertIsOn().performClick()
            assertThat(history.lastWindowHaptic()).isEqualTo(HapticFeedbackConstants.TOGGLE_OFF)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_LIST),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LIST).assertDoesNotExist()
        }
    }

    @Test
    fun afterTheSystemEndsTheAppTheHistoryComesBackOnTheRowItWasLeftOn() {
        val intent = launchIntent()
        val first = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        waitForLaunchLibrary()
        walkTrailManyTimes(title = "Gotzenalm")
        composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.libraryHistoryRow(walkKey(WALK_COUNT.toInt() - 1))),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        val leftOn = walkKey(MIDDLE_WALK)
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LIST).performScrollToKey(leftOn)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow(leftOn)).assertIsDisplayed()
        val offsetBefore = rowOffsetInList(leftOn)

        // The system ends the app in the background. Coming back is no launch: the History is
        // still on, and its list draws its loading placeholder while the library is swept again.
        val saved = Bundle()
        first.pause().stop().saveInstanceState(saved).destroy()
        Robolectric.buildActivity(MainActivity::class.java, intent).setup(saved).use { restored ->
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.libraryHistoryRow(leftOn)),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON).assertIsOn()
            composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow(leftOn)).assertIsDisplayed()
            assertWithMessage("where the row the History was left on stands after the restore")
                .that(rowOffsetInList(leftOn))
                .isWithin(1f)
                .of(offsetBefore)

            // Turned into a landscape phone, the side panel's History keeps the same row on top.
            RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
            restored.recreate()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow(leftOn)).assertIsDisplayed()
            assertWithMessage("where the row the History was left on stands in the side panel")
                .that(rowOffsetInList(leftOn))
                .isWithin(1f)
                .of(offsetBefore)
        }
    }

    /**
     * Waits for the whole library the launch writes, the imported file and the three nearby trails,
     * with the main looper running, as the launch writes them from the main thread.
     */
    private fun waitForLaunchLibrary() {
        composeRule.waitUntilMainLooperShows {
            runBlocking { hikeRepository.hikes.first() }.size == LAUNCH_LIBRARY_SIZE
        }
    }

    /** Walks [title]'s trail [WALK_COUNT] times over the spring, a little further each time. */
    private fun walkTrailManyTimes(title: String): HikeSummary = runBlocking {
        val trail = hikeRepository.hikes.first { hikes -> hikes.any { it.title == title } }.first { it.title == title }
        val route = checkNotNull(hikeRepository.observeHike(trail.id).first()).route
        val profile = RouteProfile.from(route)
        val length = profile.totalDistanceMeters
        val revision = TrailWalkRecord.routeRevision(route)
        val firstStart = clock.now().minus(Duration.ofDays(WALK_COUNT * DAYS_BETWEEN_WALKS)).toEpochMilli()
        repeat(WALK_COUNT.toInt()) { index ->
            val start = firstStart + Duration.ofDays(index * DAYS_BETWEEN_WALKS).toMillis()
            val covered = length * (index + 1) / WALK_COUNT
            val record = TrailWalkRecord(
                hikeId = trail.id.value,
                startedAtEpochMillis = start,
                coverage = TrailWalkCoverage.fromStored(listOf(0.0, covered), covered),
                bankedActiveSeconds = 3_600.0,
                phaseId = "paused",
                routeDistanceMeters = length,
                routeRevision = revision,
                walkId = walkId(index)
            )
            hikeRepository.finishWalk(record, start + Duration.ofHours(1).toMillis(), TrailWalkEndReason.ENDED)
                .getOrThrow()
        }
        trail
    }

    private fun rowOffsetInList(key: String): Float {
        val listTop = composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LIST)
            .fetchSemanticsNode().positionInRoot.y
        val rowTop = composeRule.onNodeWithTag(OpenHikesTestTags.libraryHistoryRow(key))
            .fetchSemanticsNode().positionInRoot.y
        return rowTop - listTop
    }

    private fun launchIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
            putExtra(LaunchConfigReader.EXTRA_SEED_NEARBY_TRAILS, "true")
        }
    }

    private fun walkId(index: Int): String = "history-walk-$index"

    private fun walkKey(index: Int): String = "walk:${walkId(index)}"

    private companion object {
        const val WALK_COUNT = 14L
        const val DAYS_BETWEEN_WALKS = 9L

        /** The first walk, the last of them in a list that runs newest first. */
        const val OLDEST_WALK = 0

        /** A walk with more of the History below it than any sheet or side panel shows. */
        const val MIDDLE_WALK = 10

        /** The imported file and the three nearby trails. */
        const val LAUNCH_LIBRARY_SIZE = 4
    }
}
