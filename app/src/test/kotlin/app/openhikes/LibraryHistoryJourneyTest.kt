package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import app.openhikes.testing.scrollToEnd
import com.google.common.truth.Truth.assertThat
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The library's *History* end to end: the switch turns My Hikes into the hiker's activities, a
 * walk's row opens its summary, and Back comes home to the History where the hiker left it, which
 * a rotation into the side panel keeps as well.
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

            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON).assertIsOff().performClick()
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
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON).assertIsOn().performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_LIST),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_LIST).assertDoesNotExist()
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
    }
}
