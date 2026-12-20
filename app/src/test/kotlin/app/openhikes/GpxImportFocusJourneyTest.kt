package app.openhikes

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.common.links.SharedHikeDocument
import app.openhikes.core.common.links.SharedHikeDocumentRead
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.model.SharedHikeLoad
import app.openhikes.core.testing.CrowdedTrailFixture
import app.openhikes.core.testing.FakeSharedHikeLinkSource
import app.openhikes.core.testing.SharedHikeFixtures
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.hikes.R as HikesR
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A GPX file that takes a while to read takes the map when it is ready only if the hiker chose
 * nothing else meanwhile. If they did, what they chose stays in front of them, and the imported
 * hike is kept and said in a notice whose Open action brings it up.
 *
 * Each file here comes from a document provider held until the test lets it answer, so the hiker's
 * moves land while the import is still reading, as they would with a slow cloud drive.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class GpxImportFocusJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var sharedHikeSite: FakeSharedHikeLinkSource

    private val heldFiles = mutableListOf<CountDownLatch>()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        // Never leave a reader blocked behind a test that failed before letting it go.
        heldFiles.forEach(CountDownLatch::countDown)
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }

    @Test
    fun aHikeOpenedWhileAFileFromFilesIsReadKeepsTheMap() {
        aHikeOpenedWhileAFileIsReadKeepsTheMapAndOpenBringsTheFileUp()
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun aHikeOpenedBesideTheSidePanelWhileAFileIsReadKeepsTheMap() {
        aHikeOpenedWhileAFileIsReadKeepsTheMapAndOpenBringsTheFileUp()
    }

    @Test
    fun turningThePhoneWhileAFileIsReadStillOpensItsHike() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        turningThePhoneWhileAFileIsReadStillOpensItsHikeTest()
    }

    @Test
    fun turningAPhoneWithAKeyboardWhileAFileIsReadStillOpensItsHike() {
        // Outside touch mode, as with a keyboard attached, Android focuses the side panel's docked
        // search field by itself once the turned window takes focus: the hiker searched for nothing.
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        turningThePhoneWhileAFileIsReadStillOpensItsHikeTest()
    }

    private fun turningThePhoneWhileAFileIsReadStillOpensItsHikeTest() {
        ActivityScenario.launch<MainActivity>(launchIntent(seedFixture = true)).use { scenario ->
            waitForLibraryRow(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            val release = holdFile(CROWDED_URI, CrowdedTrailFixture.gpxBytes(placeCount = 0, photoMarkerCount = 0))
            scenario.deliverNewIntentKeepingLaunchIntent(openFromFiles(CROWDED_URI))

            RuntimeEnvironment.setQualifiers("w891dp-h411dp-land")
            scenario.recreate()
            waitForLibraryRow(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            release.countDown()

            // The same back stack came back, so nothing newer was chosen: the file takes the map.
            waitForOpenedHike(CrowdedTrailFixture.TITLE)
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_LANDED_MESSAGE).assertDoesNotExist()
        }
    }

    @Test
    fun goingToAnotherAppAndBackWhileAFileIsReadStillOpensItsHike() {
        ActivityScenario.launch<MainActivity>(launchIntent(seedFixture = true)).use { scenario ->
            waitForLibraryRow(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            val release = holdFile(CROWDED_URI, CrowdedTrailFixture.gpxBytes(placeCount = 0, photoMarkerCount = 0))
            scenario.deliverNewIntentKeepingLaunchIntent(openFromFiles(CROWDED_URI))

            // The hiker checks another app and the file finishes while OpenHikes is out of sight.
            scenario.moveToState(Lifecycle.State.CREATED)
            release.countDown()
            scenario.moveToState(Lifecycle.State.RESUMED)

            waitForOpenedHike(CrowdedTrailFixture.TITLE)
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_LANDED_MESSAGE).assertDoesNotExist()
        }
    }

    @Test
    fun aSharedHikesLinkOpenedWhileAFileIsReadKeepsTheMap() {
        val linkId = SharedHikeFixtures.MADE_UP_ID
        val document = SharedHikeDocument.read(SharedHikeFixtures.goldenText(SharedHikeFixtures.THUMSEE_WALK))
        sharedHikeSite.answer(linkId, SharedHikeLoad.Loaded((document as SharedHikeDocumentRead.Read).hike))
        ActivityScenario.launch<MainActivity>(launchIntent(seedFixture = false)).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), WAIT_MILLIS)
            val release = holdFile(CROWDED_URI, CrowdedTrailFixture.gpxBytes(placeCount = 0, photoMarkerCount = 0))
            scenario.deliverNewIntentKeepingLaunchIntent(openFromFiles(CROWDED_URI))

            // The hiker taps the link in another app, and the file finishes before OpenHikes draws.
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.deliverNewIntentKeepingLaunchIntent(openSharedHikeLink(linkId))
            release.countDown()
            composeRule.waitUntilMainLooperShows { CrowdedTrailFixture.TITLE in libraryTitles() }
            scenario.moveToState(Lifecycle.State.RESUMED)

            waitForLandedNotice(CrowdedTrailFixture.TITLE)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SHARED_HIKE_ADD), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_TITLE).assertDoesNotExist()
            assertThat(libraryTitles()).containsExactly(CrowdedTrailFixture.TITLE)
        }
    }

    @Test
    fun aSecondFileOutranksTheFirstStillBeingRead() {
        ActivityScenario.launch<MainActivity>(launchIntent(seedFixture = false)).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), WAIT_MILLIS)
            val release = holdFile(CROWDED_URI, CrowdedTrailFixture.gpxBytes(placeCount = 0, photoMarkerCount = 0))
            scenario.deliverNewIntentKeepingLaunchIntent(openFromFiles(CROWDED_URI))
            registerFile(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes())
            scenario.deliverNewIntentKeepingLaunchIntent(openFromFiles(LOOP_URI))
            release.countDown()

            // Only the file opened last takes the map; the first is kept and said.
            waitForOpenedHike(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            waitForLandedNotice(CrowdedTrailFixture.TITLE)
            assertThat(libraryTitles()).containsExactly(CrowdedTrailFixture.TITLE, TestFixtures.THUMSEE_LOOP_FAST_TITLE)

            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_LANDED_DISMISS).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.GPX_IMPORT_LANDED_MESSAGE), WAIT_MILLIS)
            assertOpenedHike(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        }
    }

    @Test
    fun aFilePickedInTheLibraryOpensItsHikeWhenNothingElseWasChosen() {
        ActivityScenario.launch<MainActivity>(launchIntent(seedFixture = false)).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), WAIT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.IMPORT_GPX_BUTTON).performClick()
            scenario.pickDocument(registerFile(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes()))

            waitForOpenedHike(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_LANDED_MESSAGE).assertDoesNotExist()
        }
    }

    @Test
    fun aHikeOpenedWhileAPickedFileIsReadKeepsTheMap() {
        ActivityScenario.launch<MainActivity>(launchIntent(seedFixture = true)).use { scenario ->
            waitForLibraryRow(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            val release = holdFile(CROWDED_URI, CrowdedTrailFixture.gpxBytes(placeCount = 0, photoMarkerCount = 0))

            composeRule.onNodeWithTag(OpenHikesTestTags.IMPORT_GPX_BUTTON).performClick()
            scenario.pickDocument(Uri.parse(CROWDED_URI))
            openLibraryRow(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            release.countDown()

            waitForLandedNotice(CrowdedTrailFixture.TITLE)
            assertOpenedHike(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_LANDED_OPEN).performClick()
            waitForOpenedHike(CrowdedTrailFixture.TITLE)
        }
    }

    private fun aHikeOpenedWhileAFileIsReadKeepsTheMapAndOpenBringsTheFileUp() {
        ActivityScenario.launch<MainActivity>(launchIntent(seedFixture = true)).use { scenario ->
            waitForLibraryRow(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            val release = holdFile(CROWDED_URI, CrowdedTrailFixture.gpxBytes(placeCount = 0, photoMarkerCount = 0))
            scenario.deliverNewIntentKeepingLaunchIntent(openFromFiles(CROWDED_URI))

            openLibraryRow(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            release.countDown()

            // The file became a hike, but the hike the hiker opened keeps the map.
            waitForLandedNotice(CrowdedTrailFixture.TITLE)
            assertOpenedHike(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            assertThat(libraryTitles()).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE, CrowdedTrailFixture.TITLE)

            // Open brings the imported hike up over theirs, and Back returns to it.
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_LANDED_OPEN).performClick()
            waitForOpenedHike(CrowdedTrailFixture.TITLE)
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.GPX_IMPORT_LANDED_MESSAGE), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            waitForOpenedHike(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        }
    }

    private fun openLibraryRow(title: String) {
        composeRule.onNode(hasText(title, substring = true)).performClick()
        waitForOpenedHike(title)
    }

    private fun waitForLibraryRow(title: String) {
        composeRule.waitUntilAtLeastOneExists(hasText(title, substring = true), WAIT_MILLIS)
    }

    private fun waitForOpenedHike(title: String) {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText(title),
            WAIT_MILLIS
        )
    }

    private fun assertOpenedHike(title: String) {
        composeRule.onNode(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText(title)).assertExists()
        assertThat(
            composeRule.onAllNodes(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE)).fetchSemanticsNodes()
        ).hasSize(1)
    }

    private fun waitForLandedNotice(title: String) {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.GPX_IMPORT_LANDED_MESSAGE) and
                hasText(context.getString(HikesR.string.hikes_import_landed, title)),
            WAIT_MILLIS
        )
    }

    /** Answers the document picker Import GPX opened with [uri], the way the system does. */
    private fun ActivityScenario<MainActivity>.pickDocument(uri: Uri) {
        composeRule.waitForIdle()
        onActivity { activity ->
            val shadow = shadowOf(activity)
            val request = checkNotNull(shadow.nextStartedActivityForResult) { "Import GPX opened no picker" }
            assertThat(request.intent.action).isEqualTo(Intent.ACTION_OPEN_DOCUMENT)
            shadow.receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    /**
     * Registers a file whose provider answers only once the returned latch is counted down, the way
     * a slow cloud drive keeps a reader waiting. The wait is bounded, so a test that never lets it
     * go fails as an unreadable file rather than hanging.
     */
    private fun holdFile(uriString: String, bytes: ByteArray): CountDownLatch {
        val release = CountDownLatch(1)
        heldFiles += release
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.parse(uriString)) {
            check(release.await(WAIT_MILLIS, TimeUnit.MILLISECONDS)) { "The held file was never let go" }
            ByteArrayInputStream(bytes)
        }
        return release
    }

    private fun registerFile(uriString: String, bytes: ByteArray): Uri {
        val uri = Uri.parse(uriString)
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
        return uri
    }

    private fun openFromFiles(uriString: String): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(Uri.parse(uriString), "application/gpx+xml")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .setClassName(context, MainActivity::class.java.name)

    private fun openSharedHikeLink(linkId: SharedHikeLinkId): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("https://openhikes.app/${linkId.value}"))
            .setClassName(context, MainActivity::class.java.name)

    private fun launchIntent(seedFixture: Boolean): Intent = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        if (seedFixture) putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
    }

    private fun libraryTitles(): List<String> = runBlocking {
        hikeRepository.hikes.first().map { it.displayTitle }
    }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
        const val CROWDED_URI =
            "content://com.android.externalstorage.documents/document/primary%3ADownload%2FCrowded.gpx"
        const val LOOP_URI =
            "content://com.android.externalstorage.documents/document/primary%3ADownload%2FThumsee.gpx"
    }
}
