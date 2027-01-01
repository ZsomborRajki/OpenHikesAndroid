package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.data.di.CuratedTrailSourceModule
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.CuratedTrailSource
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import javax.inject.Inject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The app's window closed for good with *Community trails* on, in a process that lives on, as a
 * recording's does: nothing is browsed any more, so no search can run from the next window's map.
 * A window that is only made again, as for a rotation, goes on browsing.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@UninstallModules(CuratedTrailSourceModule::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class CommunityClosedWindowJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val trails = FakeCuratedTrailSource(
        trailsOutcome = CuratedTrailOutcome.Trails(listOf(CommunityTestFixtures.gruensteinTrail()))
    )

    @BindValue
    @JvmField
    val curatedTrailSource: CuratedTrailSource = trails

    @Inject
    lateinit var communitySessionStore: CommunitySessionStore

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        communitySessionStore.stopBrowsing()
    }

    @Test
    fun closingTheWindowEndsBrowsingAndMakingItAgainDoesNot() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            val chip = hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY)
            composeRule.waitUntilExactlyOneExists(chip, JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(GRUENSTEIN), JOURNEY_WAIT_MILLIS)

            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(GRUENSTEIN), JOURNEY_WAIT_MILLIS)
            assertThat(communitySessionStore.snapshot.value.isBrowsing).isTrue()
        }

        assertThat(communitySessionStore.snapshot.value.isBrowsing).isFalse()
        assertThat(trails.requestedAreas).hasSize(1)
    }

    private fun launchIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_MAP_START, "47.674,13.019")
            putExtra(LaunchConfigReader.EXTRA_COMMUNITY, CommunityScenarios.CURATED)
        }

    private companion object {
        val GRUENSTEIN = OpenHikesTestTags.communityHikeRow(
            CommunityIdentity.curated(CommunityTestFixtures.GRUENSTEIN_RELATION_ID)
        )
    }
}
