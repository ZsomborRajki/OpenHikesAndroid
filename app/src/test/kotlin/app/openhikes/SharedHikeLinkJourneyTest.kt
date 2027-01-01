package app.openhikes

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.common.links.SharedHikeDocument
import app.openhikes.core.common.links.SharedHikeDocumentRead
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.LegalLinks
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.SharedHikeCopies
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.model.SharedHikeLoad
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.testing.FakeSharedHikeLinkSource
import app.openhikes.core.testing.SharedHikeFixtures
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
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
 * A hike someone shared as an `openhikes.app` link, opened from the link. The link only shows the
 * hike over the map: nothing is saved until the hiker taps *Add to My Hikes*, a recording under
 * way goes on underneath, and an address in any other form never reaches the network. The site is
 * a seeded fake.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class SharedHikeLinkJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var site: FakeSharedHikeLinkSource

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    private val renderer: FakeTrailMapRenderer
        get() = trailMapRenderer as FakeTrailMapRenderer

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val id = SharedHikeFixtures.MADE_UP_ID
    private val walk: SharedHike = read(SharedHikeFixtures.THUMSEE_WALK)
    private val trail: SharedHike = read(SharedHikeFixtures.DRAWN_TRAIL)

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun theFilterClaimsOnlyTheSharedHikesAddress() {
        assertThat(resolves("https://openhikes.app/${id.value}")).isTrue()
        assertThat(resolves("https://openhikes.app/${id.value}/")).isTrue()
        listOf(
            "http://openhikes.app/${id.value}",
            "https://openhikes.app/",
            "https://openhikes.app/privacy",
            "https://openhikes.app/${id.value}/edit",
            "https://openhikes.app/api/hikes/${id.value}",
            "https://openhikes.app/${id.value}x",
            "https://openhikes.app/${id.value.drop(1)}",
            "https://tiles.openhikes.app/${id.value}",
            "https://example.com/${id.value}"
        ).forEach { link -> assertWithMessage(link).that(resolves(link)).isFalse() }
        // The documents Settings opens on the same site stay with the browser.
        LegalLinks.PageLanguage.entries.flatMap { listOf(it.privacyPolicyUrl, it.termsUrl, it.supportUrl) }
            .forEach { page -> assertWithMessage(page).that(resolves(page)).isFalse() }
    }

    @Test
    fun opensFromAColdStartOverTheMapAndSavesNothingUntilTheHikerAdds() {
        site.answer(id, SharedHikeLoad.Loaded(walk))

        ActivityScenario.launch<MainActivity>(linkIntent("https://openhikes.app/${id.value}")).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SHARED_HIKE_ADD), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_TITLE).assertTextEquals("Thumsee Loop")
            composeRule.waitUntilExactlyOneExists(hasText("Shared by Anna"), WAIT_MILLIS)
            // Raised from its peek in the very first frame, and staying raised, so the hike shows.
            composeRule.waitUntil(timeoutMillis = WAIT_MILLIS) { sheetTop() < rootBottom() * HALF_SHEET_TOP_AT_MOST }
            composeRule.waitForIdle()
            assertThat(sheetTop()).isLessThan(rootBottom() * HALF_SHEET_TOP_AT_MOST)
            composeRule.waitUntilMainLooperShows {
                renderer.lastOverlayState.value?.routes.orEmpty().any { it.tintHex == "#1B7F3B" }
            }
            assertThat(site.requests).containsExactly(id)
            assertThat(runBlocking { hikeRepository.hikes.first() }).isEmpty()

            composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_ADD).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE), WAIT_MILLIS)
            val saved = runBlocking { hikeRepository.hikes.first { hikes -> hikes.isNotEmpty() } }
            assertThat(saved.map { hike -> hike.id }).containsExactly(SharedHikeCopies.firstCopyId(id))
        }
    }

    @Test
    fun recreatingTheActivityAfterAddingNeitherReopensTheLinkNorAsksAgain() {
        site.answer(id, SharedHikeLoad.Loaded(walk))

        ActivityScenario.launch<MainActivity>(linkIntent("https://openhikes.app/${id.value}")).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SHARED_HIKE_ADD), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_ADD).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE), WAIT_MILLIS)

            scenario.recreate()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE), WAIT_MILLIS)
            composeRule.waitForIdle()
            assertThat(composeRule.onAllNodesWithTagCount(OpenHikesTestTags.SHARED_HIKE_TITLE)).isEqualTo(0)
            assertThat(site.requests).containsExactly(id)
            assertThat(runBlocking { hikeRepository.hikes.first() }).hasSize(1)
        }
    }

    @Test
    fun aHikeAddedBeforeOpensItsCopyInsteadOfBeingAddedAgain() {
        site.answer(id, SharedHikeLoad.Loaded(walk))

        ActivityScenario.launch<MainActivity>(linkIntent("https://openhikes.app/${id.value}")).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SHARED_HIKE_ADD), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_ADD).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE), WAIT_MILLIS)

            scenario.deliverNewIntentKeepingLaunchIntent(linkIntent("https://openhikes.app/${id.value}"))

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SHARED_HIKE_OPEN_SAVED), WAIT_MILLIS)
            assertThat(composeRule.onAllNodesWithTagCount(OpenHikesTestTags.SHARED_HIKE_ADD)).isEqualTo(0)
            composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_OPEN_SAVED).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE), WAIT_MILLIS)
            assertThat(runBlocking { hikeRepository.hikes.first() }).hasSize(1)

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
        }
    }

    @Test
    fun aLinkOpenedWhileRecordingLeavesTheRecordingGoingAndBackReturnsToIt() {
        site.answer(id, SharedHikeLoad.Loaded(trail))

        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_MILLIS)
            runBlocking { recordingController.start() }
            val sessionId = checkNotNull(recordingController.state.value.sessionId)
            scenario.deliverNewIntentKeepingLaunchIntent(linkIntent(TrailWidgetDeepLink.recordingUri()))
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_MILLIS)

            scenario.deliverNewIntentKeepingLaunchIntent(linkIntent("https://openhikes.app/${id.value}"))

            composeRule.waitUntilExactlyOneExists(hasText("Up to the Kühroint Hut"), WAIT_MILLIS)
            assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
            assertThat(recordingController.state.value.isActive).isTrue()

            Espresso.pressBack()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_MILLIS)
            assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
            assertThat(recordingController.state.value.isActive).isTrue()
            assertThat(runBlocking { hikeRepository.hikes.first() }.map { it.id })
                .doesNotContain(SharedHikeCopies.firstCopyId(id))
        }
    }

    @Test
    fun aSecondLinkReplacesTheFirstAndTheSameLinkAgainAsksNothingMore() {
        val other = checkNotNull(SharedHikeLinkId.parse("OtherTestId00000000000"))
        site.answer(id, SharedHikeLoad.Loaded(walk))
        site.answer(other, SharedHikeLoad.Loaded(trail))

        ActivityScenario.launch<MainActivity>(linkIntent("https://openhikes.app/${id.value}")).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasText("Thumsee Loop"), WAIT_MILLIS)

            scenario.deliverNewIntentKeepingLaunchIntent(linkIntent("https://openhikes.app/${other.value}/"))
            composeRule.waitUntilExactlyOneExists(hasText("Up to the Kühroint Hut"), WAIT_MILLIS)

            scenario.deliverNewIntentKeepingLaunchIntent(linkIntent("https://openhikes.app/${other.value}"))
            composeRule.waitForIdle()
            assertThat(site.requests).containsExactly(id, other).inOrder()

            composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_CLOSE).performClick()

            // The first hike was replaced, so closing the second goes straight back to the map.
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.SHARED_HIKE_TITLE), WAIT_MILLIS)
            assertThat(site.requests).containsExactly(id, other).inOrder()
        }
    }

    @Test
    fun thePlacesArePinnedOnlyWhileTheirPageIsOpen() {
        val other = checkNotNull(SharedHikeLinkId.parse("OtherTestId00000000000"))
        site.answer(id, SharedHikeLoad.Loaded(walk))
        site.answer(other, SharedHikeLoad.Loaded(trail))

        ActivityScenario.launch<MainActivity>(linkIntent("https://openhikes.app/${id.value}")).use { scenario ->
            composeRule.waitUntilMainLooperShows { pinnedNames() == listOf("Bench", "Parking by the Lake") }

            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasText("Thumsee Loop"), WAIT_MILLIS)
            composeRule.waitUntilMainLooperShows { pinnedNames() == listOf("Bench", "Parking by the Lake") }

            scenario.deliverNewIntentKeepingLaunchIntent(linkIntent("https://openhikes.app/${other.value}"))
            composeRule.waitUntilMainLooperShows { pinnedNames() == listOf("Kühroint") }

            composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_CLOSE).performClick()
            composeRule.waitUntilMainLooperShows { pinnedNames().isEmpty() }
            assertThat(runBlocking { hikeRepository.hikes.first() }).isEmpty()
        }
    }

    @Test
    fun noSignalSaysSoAndTryAgainOpensTheHike() {
        site.answer(id, SharedHikeLoad.Offline)

        ActivityScenario.launch<MainActivity>(linkIntent("https://openhikes.app/${id.value}")).use {
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.sharedHikeProblem("offline")),
                WAIT_MILLIS
            )
            assertThat(composeRule.onAllNodesWithTagCount(OpenHikesTestTags.SHARED_HIKE_ADD)).isEqualTo(0)

            site.answer(id, SharedHikeLoad.Loaded(walk))
            composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_TRY_AGAIN).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SHARED_HIKE_ADD), WAIT_MILLIS)
            assertThat(site.requests).containsExactly(id, id)
        }
    }

    @Test
    fun aLinkThatIsGoneOffersNoTryAgain() {
        site.answer(id, SharedHikeLoad.NotFound)

        ActivityScenario.launch<MainActivity>(linkIntent("https://openhikes.app/${id.value}")).use {
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.sharedHikeProblem("not_found")),
                WAIT_MILLIS
            )
            assertThat(composeRule.onAllNodesWithTagCount(OpenHikesTestTags.SHARED_HIKE_TRY_AGAIN)).isEqualTo(0)
        }
    }

    @Test
    fun rotatingWhileTheSiteIsSlowAsksOnlyOnce() {
        val gate = CompletableDeferred<Unit>()
        site.gate = gate
        site.answer(id, SharedHikeLoad.Loaded(walk))

        ActivityScenario.launch<MainActivity>(linkIntent("https://openhikes.app/${id.value}")).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SHARED_HIKE_LOADING), WAIT_MILLIS)

            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SHARED_HIKE_LOADING), WAIT_MILLIS)
            gate.complete(Unit)

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SHARED_HIKE_ADD), WAIT_MILLIS)
            assertThat(site.requests).containsExactly(id)
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun opensInTheSidePanelBesideTheMap() {
        site.answer(id, SharedHikeLoad.Loaded(walk))

        ActivityScenario.launch<MainActivity>(linkIntent("https://openhikes.app/${id.value}")).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SHARED_HIKE_ADD), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_TITLE).assertTextEquals("Thumsee Loop")
        }
    }

    @Test
    fun anAddressInAnyOtherFormNeverReachesTheNetwork() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_MILLIS)
            listOf(
                "https://evil.example/${id.value}",
                "https://openhikes.app:8443/${id.value}",
                "https://someone@openhikes.app/${id.value}",
                "https://openhikes.app/%2F${id.value}",
                "https://openhikes.app/${id.value}%2Fedit",
                "https://openhikes.app/${id.value}/edit",
                "http://openhikes.app/${id.value}",
                "https://openhikes.app/${id.value}?q=" + "a".repeat(SharedHikeLinkId.MAX_LINK_LENGTH)
            ).forEach { link -> scenario.deliverNewIntentKeepingLaunchIntent(linkIntent(link)) }
            // A link named as something to send, not to view, is not opened either.
            scenario.deliverNewIntentKeepingLaunchIntent(
                linkIntent("https://openhikes.app/${id.value}").setAction(Intent.ACTION_SEND)
            )
            composeRule.waitForIdle()

            assertThat(site.requests).isEmpty()
            assertThat(composeRule.onAllNodesWithTagCount(OpenHikesTestTags.SHARED_HIKE_TITLE)).isEqualTo(0)
        }
    }

    @Test
    fun reopeningTheAppFromRecentsAsksTheSiteNothingAgain() {
        val reopened = linkIntent("https://openhikes.app/${id.value}")
            .addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        ActivityScenario.launch<MainActivity>(reopened).use {
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_MILLIS)
            composeRule.waitForIdle()
            assertThat(site.requests).isEmpty()
            assertThat(composeRule.onAllNodesWithTagCount(OpenHikesTestTags.SHARED_HIKE_TITLE)).isEqualTo(0)
        }
    }

    @Test
    fun theAppAsksTheSiteNothingUntilALinkIsOpened() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use {
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_MILLIS)
            composeRule.waitForIdle()
            assertThat(site.requests).isEmpty()
        }
    }

    private fun resolves(link: String): Boolean = context.packageManager
        .queryIntentActivities(
            Intent(Intent.ACTION_VIEW, Uri.parse(link))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(context.packageName),
            PackageManager.MATCH_DEFAULT_ONLY
        )
        .any { it.activityInfo.name == MainActivity::class.java.name }

    private fun read(name: String): SharedHike =
        (SharedHikeDocument.read(SharedHikeFixtures.goldenText(name)) as SharedHikeDocumentRead.Read).hike

    private fun linkIntent(link: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
        .setClass(context, MainActivity::class.java)
        .withTestLaunchConfig()

    private fun homeIntent(): Intent = Intent(context, MainActivity::class.java).withTestLaunchConfig()

    private fun Intent.withTestLaunchConfig(): Intent = apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
        putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
    }

    private fun pinnedNames(): List<String> = renderer.lastTrailPlacesOverlay.value?.pins.orEmpty().map { it.name }

    private fun sheetTop(): Float = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET, useUnmergedTree = true)
        .getUnclippedBoundsInRoot().top.value

    private fun rootBottom(): Float =
        composeRule.onNodeWithTag(OpenHikesTestTags.APP_ROOT).getUnclippedBoundsInRoot().bottom.value

    private fun ComposeTestRule.onAllNodesWithTagCount(tag: String): Int =
        onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS

        /** The half-height sheet's top sits at 48% of the window; its peek far lower. */
        const val HALF_SHEET_TOP_AT_MOST = 0.6f
    }
}
