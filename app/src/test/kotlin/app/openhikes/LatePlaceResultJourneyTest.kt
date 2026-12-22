package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.data.di.MapPlaceSearchModule
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapPlaceSearchSource
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.MapSearchResult
import app.openhikes.core.testing.FakeMapPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailMapRenderer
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A place search submitted on a slow connection and answered late: it opens nothing over what the
 * hiker has chosen since, but still opens if they only turned the phone while they waited.
 *
 * The answer comes whether or not the search was cancelled, as the platform geocoder's callback may.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@UninstallModules(MapPlaceSearchModule::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class LatePlaceResultJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val lateAnswer = CompletableDeferred<MapSearchResult>()
    private val placeSource = FakeMapPlaceSearchSource().apply {
        resolveProvider = { _, _ -> withContext(NonCancellable) { lateAnswer.await() } }
    }

    @BindValue
    @JvmField
    val placeSearchSource: MapPlaceSearchSource = placeSource

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var communitySessionStore: CommunitySessionStore

    private val renderer: FakeTrailMapRenderer
        get() = trailMapRenderer as FakeTrailMapRenderer

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        communitySessionStore.stopBrowsing()
        communitySessionStore.clearTitleSearch()
    }

    @Test
    fun aCommunityTrailOpenedMeanwhileStaysOpenAndKeepsTheMap() {
        ActivityScenario.launch<MainActivity>(searchIntent(CommunityScenarios.CURATED)).use { _ ->
            submitSearch("Lattenberg")
            val row = OpenHikesTestTags.communityHikeRow(CommunityIdentity.curated(4_811_001L))
            composeRule.waitUntilExactlyOneExists(hasTestTag(row), WAIT_MILLIS)
            composeRule.onNodeWithTag(row).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN), WAIT_MILLIS)

            answerLate()

            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN).assertIsDisplayed()
            assertPlaceNeverOpened()
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun aPinDroppedBesideTheSearchMeanwhileStaysOpen() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            submitSearch("Watzmann")
            composeRule.runOnIdle { renderer.simulateMapLongPress(PRESSED) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)

            answerLate()

            composeRule.onNodeWithText("Dropped pin").assertIsDisplayed()
            assertThat(renderer.lastPlaceMarker.value?.coordinate).isEqualTo(PRESSED)
            assertThat(renderer.handledCommands.value.none(::movesToThePlace)).isTrue()
        }
    }

    @Test
    fun turningThePhoneAndBackKeepsTheSearchAndItsPlaceStillOpens() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { scenario ->
            submitSearch("Watzmann")
            RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), WAIT_MILLIS)
            RuntimeEnvironment.setQualifiers("w411dp-h891dp-port")
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT_MILLIS)

            answerLate()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.onNodeWithText("Watzmann").assertIsDisplayed()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT_MILLIS)
            composeRule.waitUntilMainLooperShows(WAIT_MILLIS) { renderer.handledCommands.value.any(::movesToThePlace) }

            // Closing the place returns to an empty pill, not to the search it came from.
            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_CLOSE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).assertDoesNotExist()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON), WAIT_MILLIS)
        }
    }

    @Test
    fun aSearchPastedAndSubmittedAtOnceStillOpensItsPlace() = assertPastedSearchOpensItsPlace()

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun aSearchPastedAndSubmittedAtOnceBesideTheMapStillOpensItsPlace() = assertPastedSearchOpensItsPlace()

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun aHikeTappedOnTheMapAsTheAnswerComesStaysOpen() {
        ActivityScenario.launch<MainActivity>(searchIntent(seedTrails = true)).use { _ ->
            composeRule.waitUntilMainLooperShows(WAIT_MILLIS) {
                renderer.lastOverlayState.value?.libraryLines.orEmpty().isNotEmpty()
            }
            submitSearch("Watzmann")
            composeRule.runOnIdle {
                renderer.simulateCameraMove(MapCameraState(center = GOTZENALM, zoom = 14.0))
                renderer.simulateMapTap(GOTZENALM)
                lateAnswer.complete(MapSearchResult.Found(WATZMANN))
            }

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText("Gotzenalm"),
                WAIT_MILLIS
            )
            composeRule.waitForIdle()
            assertPlaceNeverOpened()
        }
    }

    @Test
    fun typingOnAsTheAnswerComesKeepsTheSearchOpen() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            submitSearch("Watzmann")
            val field = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).fetchSemanticsNode().config
            composeRule.runOnIdle {
                lateAnswer.complete(MapSearchResult.Found(WATZMANN))
                field[SemanticsActions.SetText].action?.invoke(AnnotatedString("Watzmannhaus"))
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertTextContains("Watzmannhaus")
            assertPlaceNeverOpened()
        }
    }

    @Test
    fun leavingTheSearchWithBackDropsItsPlace() = assertBackDropsThePlace()

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun leavingTheSearchBesideTheMapWithBackDropsItsPlace() = assertBackDropsThePlace()

    private fun assertBackDropsThePlace() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            submitSearch("Watzmann")
            Espresso.pressBack()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON), WAIT_MILLIS)

            answerLate()

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsDisplayed()
            assertPlaceNeverOpened()
        }
    }

    /** Pastes and presses Enter before the app draws again, as a hardware keyboard can. */
    private fun assertPastedSearchOpensItsPlace() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            val field = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).fetchSemanticsNode().config
            composeRule.runOnUiThread {
                field[SemanticsActions.RequestFocus].action?.invoke()
                field[SemanticsActions.SetText].action?.invoke(AnnotatedString("Watzmann"))
                field[SemanticsActions.OnImeAction].action?.invoke()
            }
            composeRule.waitUntilMainLooperShows(WAIT_MILLIS) { placeSource.resolveRequests.isNotEmpty() }

            answerLate()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.onNodeWithText("Watzmann").assertIsDisplayed()
        }
    }

    private fun submitSearch(text: String) {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement(text)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performImeAction()
        composeRule.waitUntilMainLooperShows(WAIT_MILLIS) { placeSource.resolveRequests.isNotEmpty() }
    }

    private fun answerLate() {
        composeRule.runOnIdle { lateAnswer.complete(MapSearchResult.Found(WATZMANN)) }
        composeRule.waitForIdle()
    }

    private fun assertPlaceNeverOpened() {
        composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN).assertDoesNotExist()
        assertThat(renderer.lastPlaceMarker.value).isNull()
        assertThat(renderer.handledCommands.value.none(::movesToThePlace)).isTrue()
    }

    private fun movesToThePlace(command: MapCameraCommand): Boolean =
        command is MapCameraCommand.MoveTo && command.center == WATZMANN.coordinate

    private fun searchIntent(communityScenario: String? = null, seedTrails: Boolean = false): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            if (communityScenario != null) putExtra(LaunchConfigReader.EXTRA_COMMUNITY, communityScenario)
            if (seedTrails) putExtra(LaunchConfigReader.EXTRA_SEED_NEARBY_TRAILS, "true")
        }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
        val PRESSED = GeoCoordinate(latitude = 47.80, longitude = 12.70)
        val GOTZENALM = GeoCoordinate(latitude = 47.581, longitude = 13.001)
        val WATZMANN = MapPlaceSuggestion(
            id = "watzmann",
            title = "Watzmann",
            coordinate = GeoCoordinate(latitude = 47.5546, longitude = 12.9221)
        )
    }
}
