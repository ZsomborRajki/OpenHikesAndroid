package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isNotSelected
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
class WalkInstrumentedTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Before
    fun setUp() {
        hiltRule.inject()
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun seededWalkHistorySummaryAndManualFollowControlsPassAccessibilityChecks() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
            putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
            putExtra(LaunchConfigReader.EXTRA_SEED_WALKS, TestFixtures.SEED_WALK_HALF_LOOP)
        }

        ActivityScenario.launch<MainActivity>(intent).use {
            composeRule.awaitAtLeastOne(hasText("Thumsee Loop", substring = true))
            composeRule.onNode(hasText("Thumsee Loop", substring = true)).performClick()
            composeRule.awaitExactlyOne(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN))
            composeRule.onRoot().tryPerformAccessibilityChecks()

            val warnings = hasTestTag(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON)
            composeRule.onNode(warnings).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE).performClick()
            composeRule.awaitExactlyOne(hasTestTag(OpenHikesTestTags.WALK_CONTROLS))
            composeRule.awaitDisplayed(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON)
            composeRule.onNode(warnings)
                .assertContentDescriptionContains("Junction Warnings")
                .assertIsNotSelected()
                .performClick()
            composeRule.awaitExactlyOne(warnings and isSelected())
            composeRule.onRoot().tryPerformAccessibilityChecks()
            composeRule.onNode(warnings).performClick()
            composeRule.awaitExactlyOne(warnings and isNotSelected())

            val seededWalk = awaitSeededHalfLoopWalk()
            assertThat(seededWalk.endReason).isEqualTo(TrailWalkEndReason.ENDED)
            assertThat(seededWalk.coveredFraction).isWithin(FRACTION_TOLERANCE).of(HALF_LOOP_FRACTION)

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("segment_tabs")
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SEGMENT_HISTORY).performClick()
            // The active walk card sits above the history and the list is lazy, so on a phone's
            // half-height sheet the walk's row is not composed until the list scrolls to it.
            val detailList = hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            composeRule.awaitExactlyOne(detailList and hasLazyItemKey(seededWalk.id))
            composeRule.onNode(detailList).performScrollToKey(seededWalk.id)
            val walkRow = hasTestTag(OpenHikesTestTags.walkRow(seededWalk.id))
            composeRule.awaitExactlyOne(walkRow)
            composeRule.onNode(walkRow and hasText("50%", substring = true)).assertIsDisplayed()
            composeRule.onRoot().tryPerformAccessibilityChecks()
            composeRule.onNode(walkRow).performClick()

            composeRule.awaitExactlyOne(hasTestTag(OpenHikesTestTags.WALK_SUMMARY_SCREEN))
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_COMPLETION)
                .assertIsDisplayed()
                .assertContentDescriptionContains("50 percent complete", substring = true)
            composeRule.onRoot().tryPerformAccessibilityChecks()
        }
    }

    /**
     * Reads the walk the HalfLoop fixture seeds, so a seeding failure fails here rather than as a
     * missing history row.
     */
    private fun awaitSeededHalfLoopWalk(): HikeWalk {
        val hikeId = runBlocking { hikeRepository.hikes.first { it.isNotEmpty() }.single().id }
        var walks = emptyList<HikeWalk>()
        composeRule.waitUntil(DEVICE_WAIT_MILLIS) {
            walks = runBlocking { hikeRepository.observeWalks(hikeId).first() }
            walks.isNotEmpty()
        }
        return walks.single()
    }

    private fun hasLazyItemKey(key: Any): SemanticsMatcher = SemanticsMatcher("has lazy item key $key") { node ->
        val indexForKey = node.config.getOrNull(SemanticsProperties.IndexForKey)
        indexForKey != null && indexForKey(key) >= 0
    }

    private companion object {
        const val HALF_LOOP_FRACTION = 0.5
        const val FRACTION_TOLERANCE = 0.001
    }
}
