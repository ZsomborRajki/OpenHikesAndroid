package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.SeededPhotoGenerator
import app.openhikes.core.data.di.CommonsPhotoSourceModule
import app.openhikes.core.model.CommonsPhotoSource
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.feature.community.R as CommunityR
import app.openhikes.feature.hikes.R as HikesR
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import javax.inject.Inject
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A community trail saved while its photos are still arriving, whose preview the hiker leaves
 * before they have: the save ends anyway, and how is said where the hiker is by then.
 *
 * Its first photo arrives and its second never does, so only leaving the preview ends the search
 * the save waits for.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@UninstallModules(CommonsPhotoSourceModule::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class CommunitySaveAfterLeavingJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val photos = CommunityTestFixtures.sampleCommonsPhotos()

    @BindValue
    @JvmField
    val commonsPhotoSource: CommonsPhotoSource = FakeCommonsPhotoSource(trailPhotos = photos.take(1)).apply {
        stagedTrailPhotoBytes = SeededPhotoGenerator.generateJpeg(seed = 1)
        reportsLandings = true
        undeliveredPhotos = photos.drop(1)
        afterLanding = { awaitCancellation() }
    }

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var communitySessionStore: CommunitySessionStore

    private val trailId = CommunityIdentity.curated(4_811_001L)

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        communitySessionStore.stopBrowsing()
    }

    @Test
    fun theTrailIsInMyHikesAndSaidWithoutOpeningByItself() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { _ ->
            saveTrailAndLeave()

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.GPX_IMPORT_LANDED_MESSAGE) and
                    hasText(string(HikesR.string.hikes_import_landed, TRAIL_TITLE)),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(trailId)).assertExists()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).assertDoesNotExist()

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
            val saved = library().single()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.hikeRow(saved.id.value)),
                JOURNEY_WAIT_MILLIS
            )

            // Its hike has the photo that arrived, and offers to fetch the one that had not.
            assertThat(runBlocking { hikeRepository.observeHike(saved.id).first() }?.photos).hasSize(1)
            assertThat(runBlocking { hikeRepository.observeMissingCommunityPhotoCount(saved.id).first() }).isEqualTo(1)
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_LANDED_OPEN).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("photos")
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_RETRY_COMMUNITY_PHOTOS_BUTTON),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_RETRY_COMMUNITY_PHOTOS_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
        }
    }

    @Test
    fun aSaveThatFailsIsSaidOverWhateverTheHikerIsLookingAt() {
        ActivityScenario.launch<MainActivity>(launchIntent(failsFirstSave = true)).use { _ ->
            saveTrailAndLeave()

            val failure = hasAnyAncestor(isDialog()) and
                hasText(string(CommunityR.string.community_preview_import_failed))
            composeRule.waitUntilExactlyOneExists(failure, JOURNEY_WAIT_MILLIS)
            composeRule.onNode(hasAnyAncestor(isDialog()) and hasText(TRAIL_TITLE)).assertExists()
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_SAVE_FAILURE_DISMISS)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitUntilDoesNotExist(failure, JOURNEY_WAIT_MILLIS)
            assertThat(library()).isEmpty()
        }
    }

    private fun saveTrailAndLeave() {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY),
            JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.communityHikeRow(trailId)),
            JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(trailId)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.communityPhotoTile(0)), JOURNEY_WAIT_MILLIS)

        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_IMPORT_TOOLBAR_BUTTON).performClick()
        composeRule.waitForIdle()
        assertThat(library()).isEmpty()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PREVIEW_BACK).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN), JOURNEY_WAIT_MILLIS)
    }

    private fun library(): List<HikeSummary> = runBlocking { hikeRepository.hikes.first() }

    private fun string(id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private fun launchIntent(failsFirstSave: Boolean = false): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, true)
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, true)
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, true)
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, true)
            putExtra(LaunchConfigReader.EXTRA_MAP_START, "47.7215,12.8250")
            putExtra(LaunchConfigReader.EXTRA_COMMUNITY, CommunityScenarios.CURATED)
            if (failsFirstSave) putExtra(LaunchConfigReader.EXTRA_FAIL_FIRST_SAVE, true)
        }

    private companion object {
        const val TRAIL_TITLE = "Lattenberg Rundweg"
    }
}
