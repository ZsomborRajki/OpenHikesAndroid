package app.openhikes

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.testing.CrowdedTrailFixture
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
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
 * Several GPX files picked in one trip to the file picker, or shared to OpenHikes at once, become
 * hikes one file after another: a broken file keeps none of the others from being imported, the
 * last file's hike opens, and one summary names the file that failed and the one that left a
 * place out. Turning the phone mid-batch imports nothing twice.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class GpxBatchImportJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var hikeRepository: HikeRepository

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val heldFiles = mutableListOf<CountDownLatch>()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun releaseHeldFiles() {
        heldFiles.forEach(CountDownLatch::countDown)
    }

    @Test
    fun severalPickedFilesBecomeHikesAndSayOnceWhatFailedAndWhatWasLeftOut() {
        ActivityScenario.launch<MainActivity>(libraryIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), WAIT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.IMPORT_GPX_BUTTON).performClick()
            scenario.pickDocuments(registerBatchFiles())

            // The last file's hike takes the map, as after importing several files on iOS.
            waitForOpenedHike(CrowdedTrailFixture.TITLE)
            assertThat(libraryTitles()).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE, CrowdedTrailFixture.TITLE)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()

            val summary = hasText(EXPECTED_SUMMARY) and
                hasAnyAncestor(hasTestTag(OpenHikesTestTags.HIKE_IMPORT_SUMMARY))
            composeRule.waitUntilExactlyOneExists(summary, WAIT_MILLIS)
            // One polite live region, so TalkBack reads the whole summary once.
            composeRule.onNode(
                summary and SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
            ).assertExists()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_IMPORT_ERROR).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_IMPORT_REPORT).assertDoesNotExist()
        }
    }

    @Test
    fun severalFilesSharedFromAnotherAppLandOnceWithOneSummary() {
        ActivityScenario.launch<MainActivity>(libraryIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), WAIT_MILLIS)

            scenario.deliverNewIntentKeepingLaunchIntent(shareSeveral(registerBatchFiles()))

            waitForOpenedHike(CrowdedTrailFixture.TITLE)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.GPX_IMPORT_SUMMARY_MESSAGE) and hasText(EXPECTED_SUMMARY),
                WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_FAILURE_DIALOG).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_DIALOG).assertDoesNotExist()
            assertThat(libraryTitles()).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE, CrowdedTrailFixture.TITLE)

            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_SUMMARY_DISMISS).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.GPX_IMPORT_SUMMARY_DIALOG), WAIT_MILLIS)
        }
    }

    @Test
    fun turningThePhoneMidBatchImportsEachFileOnce() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        ActivityScenario.launch<MainActivity>(libraryIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), WAIT_MILLIS)
            val loop = registerFile(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes())
            val release = holdFile(CROWDED_URI, CrowdedTrailFixture.gpxBytes(placeCount = 0, photoMarkerCount = 0))

            composeRule.onNodeWithTag(OpenHikesTestTags.IMPORT_GPX_BUTTON).performClick()
            scenario.pickDocuments(listOf(loop, Uri.parse(CROWDED_URI)))
            composeRule.waitUntilExactlyOneExists(hasText("Importing file 2 of 2…"), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.IMPORT_GPX_STOP_BUTTON).assertExists()

            RuntimeEnvironment.setQualifiers("w891dp-h411dp-land")
            scenario.recreate()
            release.countDown()

            waitForOpenedHike(CrowdedTrailFixture.TITLE)
            assertThat(libraryTitles()).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE, CrowdedTrailFixture.TITLE)
        }
    }

    /** Answers the document picker Import GPX opened with [uris], picked together. */
    private fun ActivityScenario<MainActivity>.pickDocuments(uris: List<Uri>) {
        composeRule.waitForIdle()
        onActivity { activity ->
            val shadow = shadowOf(activity)
            val request = checkNotNull(shadow.nextStartedActivityForResult) { "Import GPX opened no picker" }
            assertThat(request.intent.action).isEqualTo(Intent.ACTION_OPEN_DOCUMENT)
            assertThat(request.intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)).isTrue()
            shadow.receiveResult(request.intent, Activity.RESULT_OK, Intent().apply { clipData = clipOf(uris) })
        }
    }

    private fun shareSeveral(uris: List<Uri>): Intent = Intent(Intent.ACTION_SEND_MULTIPLE)
        .setType("application/gpx+xml")
        .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .setClassName(context, MainActivity::class.java.name)
        .apply { clipData = clipOf(uris) }

    private fun clipOf(uris: List<Uri>): ClipData = ClipData.newRawUri(null, uris.first()).apply {
        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
    }

    private fun registerBatchFiles(): List<Uri> = listOf(
        registerFile(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes()),
        registerFile(BROKEN_URI, "<gpx><trk>".encodeToByteArray()),
        registerFile(CROWDED_URI, CrowdedTrailFixture.gpxBytes(placeCount = 201, photoMarkerCount = 0))
    )

    private fun registerFile(uriString: String, bytes: ByteArray): Uri {
        val uri = Uri.parse(uriString)
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
        return uri
    }

    /** A file whose provider answers only once the latch is let go, like a slow cloud drive. */
    private fun holdFile(uriString: String, bytes: ByteArray): CountDownLatch {
        val release = CountDownLatch(1)
        heldFiles += release
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.parse(uriString)) {
            check(release.await(WAIT_MILLIS, TimeUnit.MILLISECONDS)) { "The held file was never let go" }
            ByteArrayInputStream(bytes)
        }
        return release
    }

    private fun waitForOpenedHike(title: String) {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText(title),
            WAIT_MILLIS
        )
    }

    private fun libraryTitles(): List<String> = runBlocking { hikeRepository.hikes.first().map { it.displayTitle } }

    private fun libraryIntent(): Intent = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
    }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
        const val LOOP_URI = "content://com.android.externalstorage.documents/document/primary%3ADay%201.gpx"
        const val BROKEN_URI = "content://com.android.externalstorage.documents/document/primary%3ADay%202.gpx"
        const val CROWDED_URI = "content://com.android.externalstorage.documents/document/primary%3ADay%203.gpx"

        // Robolectric's documents have no display name, so each is named by its place in the pick,
        // never by its URI's last segment (`primary:Day 2.gpx`), a path the hiker did not choose.
        val EXPECTED_SUMMARY = listOf(
            "Imported 2 hikes.",
            "1 file couldn’t be imported.",
            "File 2: This file couldn’t be read. " +
                "Check that it’s a .gpx file or a hike shared with its photos.",
            "File 3: 1 more place wasn’t imported, because one file can bring only so many."
        ).joinToString(separator = "\n")
    }
}
