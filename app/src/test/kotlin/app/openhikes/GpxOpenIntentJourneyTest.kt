package app.openhikes

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.testing.CrowdedTrailFixture
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.hikes.R as HikesR
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.io.ByteArrayInputStream
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A GPX file another app hands OpenHikes, opened from Files or shared to it, becomes hikes through
 * the library's own bounded import, whether OpenHikes starts for it or is already open.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, qualifiers = "w411dp-h891dp-port")
class GpxOpenIntentJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var hikeRepository: HikeRepository

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun coldLaunchFromFilesImportsTheFileAndOpensItsHike() {
        // Android maps no MIME type to .gpx, so the system file manager labels one as binary data.
        val fileUri = registerFile(FILES_DOCUMENT_URI, TestFixtures.thumseeLoopFastGpxBytes())
        val openFromFiles = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(fileUri, "application/octet-stream")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        ActivityScenario.launch<MainActivity>(resolvedToMainActivity(openFromFiles)).use {
            waitForOpenedHike(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            assertThat(libraryTitles()).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            // A file that left nothing out has nothing more to say.
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_DIALOG).assertDoesNotExist()
        }
    }

    @Test
    fun coldLaunchForACrowdedFileKeepsItsHikeAndSaysWhatItLeftOutOnceAcrossRotation() {
        val fileUri = registerFile(
            CROWDED_DOCUMENT_URI,
            CrowdedTrailFixture.gpxBytes(placeCount = 201, photoMarkerCount = 201)
        )
        val openFromFiles = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(fileUri, "application/octet-stream")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        ActivityScenario.launch<MainActivity>(resolvedToMainActivity(openFromFiles)).use { scenario ->
            // The hike is kept with the first places and photo markers, and opened all the same.
            waitForOpenedHike(CrowdedTrailFixture.TITLE)
            assertThat(keptPlacesAndPhotos(CrowdedTrailFixture.TITLE)).isEqualTo(200 to 200)
            waitForReport(
                context.resources.getQuantityString(HikesR.plurals.hikes_import_report_past_limit, 1, 1) + " " +
                    context.resources.getQuantityString(
                        HikesR.plurals.hikes_import_report_photo_markers_past_limit,
                        1,
                        1
                    )
            )

            // Turning the phone keeps the report up, unread, rather than losing or repeating it.
            RuntimeEnvironment.setQualifiers("w891dp-h411dp-land")
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.GPX_IMPORT_REPORT_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_DISMISS).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.GPX_IMPORT_REPORT_DIALOG))

            // Once dismissed it stays dismissed, and the file is never imported twice.
            RuntimeEnvironment.setQualifiers("w411dp-h891dp-port")
            scenario.recreate()
            waitForOpenedHike(CrowdedTrailFixture.TITLE)
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_DIALOG).assertDoesNotExist()
            assertThat(libraryTitles()).containsExactly(CrowdedTrailFixture.TITLE)
        }
    }

    @Test
    fun aFileSharedIntoTheOpenAppSaysWhichPhotoMarkersItLeftOut() {
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), WAIT_TIMEOUT_MILLIS)

            val attachmentUri = registerFile(
                MAIL_ATTACHMENT_URI,
                CrowdedTrailFixture.gpxBytes(placeCount = 200, photoMarkerCount = 202)
            )
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "application/gpx+xml"
                putExtra(Intent.EXTRA_STREAM, attachmentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            scenario.deliverToOpenApp(share)

            waitForOpenedHike(CrowdedTrailFixture.TITLE)
            // Only the photo markers went past their cap: the places, at theirs, are never mentioned.
            waitForReport(
                context.resources.getQuantityString(
                    HikesR.plurals.hikes_import_report_photo_markers_past_limit,
                    2,
                    2
                )
            )
            assertThat(keptPlacesAndPhotos(CrowdedTrailFixture.TITLE)).isEqualTo(200 to 200)
        }
    }

    @Test
    fun aSharedFileOfSeveralTracksAsksWhichToKeepAndOpensTheFirstKept() {
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), WAIT_TIMEOUT_MILLIS)

            val attachmentUri = registerFile(MAIL_ATTACHMENT_URI, TWO_DAY_TRAVERSE_GPX.encodeToByteArray())
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "application/gpx+xml"
                putExtra(Intent.EXTRA_STREAM, attachmentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            scenario.deliverToOpenApp(share)

            // Files and share targets ask the same track choice the library's picker does.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.GPX_TRACK_CHOICE_IMPORT),
                WAIT_TIMEOUT_MILLIS
            )
            assertThat(libraryTitles()).isEmpty()
            composeRule.onNodeWithTag(OpenHikesTestTags.gpxTrackOption(0)).performScrollTo().performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_TRACK_CHOICE_IMPORT).performClick()

            waitForOpenedHike(DAY_TWO_TITLE)
            assertThat(libraryTitles()).containsExactly(DAY_TWO_TITLE)
        }
    }

    @Test
    fun fileThatCannotBecomeAHikeExplainsWhyOnWhicheverScreenIsUp() {
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), WAIT_TIMEOUT_MILLIS)

            val brokenUri = registerFile(BROKEN_FILE_URI, "<gpx><trk>".encodeToByteArray())
            val openFromFiles = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(brokenUri, "application/gpx+xml")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            scenario.deliverToOpenApp(openFromFiles)

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.GPX_IMPORT_FAILURE_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithText(context.getString(HikesR.string.hikes_import_error_unreadable))
                .assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_FAILURE_DISMISS).performClick()

            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.GPX_IMPORT_FAILURE_DIALOG))
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).assertDoesNotExist()
            assertThat(libraryTitles()).isEmpty()
        }
    }

    /**
     * Hands [intent] to the open activity the way the platform does when OpenHikes is already
     * running. The launch intent is put back afterwards: `ActivityScenario` only follows an activity
     * whose intent still matches the one it launched, and would otherwise wait forever to see it
     * close.
     */
    private fun ActivityScenario<MainActivity>.deliverToOpenApp(intent: Intent) {
        val resolved = resolvedToMainActivity(intent)
        onActivity { activity ->
            val launchIntent = activity.intent
            activity.deliverNewIntent(resolved)
            activity.intent = launchIntent
        }
    }

    private fun registerFile(uriString: String, bytes: ByteArray): Uri {
        val uri = Uri.parse(uriString)
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
        return uri
    }

    /** Resolves [intent] the way the system does, proving the manifest offers OpenHikes for it. */
    private fun resolvedToMainActivity(intent: Intent): Intent {
        val match = context.packageManager.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(0L))
        assertThat(match?.activityInfo?.name).isEqualTo(MainActivity::class.java.name)
        return Intent(intent).setClassName(context, MainActivity::class.java.name)
    }

    private fun waitForOpenedHike(title: String) {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText(title),
            WAIT_TIMEOUT_MILLIS
        )
    }

    private fun waitForReport(message: String) {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.GPX_IMPORT_REPORT_MESSAGE) and hasText(message),
            WAIT_TIMEOUT_MILLIS
        )
    }

    private fun keptPlacesAndPhotos(title: String): Pair<Int, Int> = runBlocking {
        val id = hikeRepository.hikes.first().single { it.displayTitle == title }.id
        val hike = checkNotNull(hikeRepository.observeHike(id).first())
        hike.places.size to hike.photos.size
    }

    private fun libraryTitles(): List<String> = runBlocking {
        hikeRepository.hikes.first().map { it.displayTitle }
    }

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
        const val FILES_DOCUMENT_URI =
            "content://com.android.externalstorage.documents/document/primary%3ADownload%2FThumsee.gpx"
        const val BROKEN_FILE_URI =
            "content://com.android.externalstorage.documents/document/primary%3ADownload%2FBroken.gpx"
        const val CROWDED_DOCUMENT_URI =
            "content://com.android.externalstorage.documents/document/primary%3ADownload%2FCrowded.gpx"
        const val MAIL_ATTACHMENT_URI = "content://com.example.mail.attachments/message/7/attachment/2"
        const val DAY_ONE_TITLE = "Thumsee Traverse Day 1"
        const val DAY_TWO_TITLE = "Thumsee Traverse Day 2"
        val TWO_DAY_TRAVERSE_GPX = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="OpenHikesTests" xmlns="http://www.topografix.com/GPX/1/1">
              <trk><name>$DAY_ONE_TITLE</name><trkseg>
                <trkpt lat="47.7184" lon="12.8318"/>
                <trkpt lat="47.7192" lon="12.8336"/>
                <trkpt lat="47.7201" lon="12.8352"/>
              </trkseg></trk>
              <trk><name>$DAY_TWO_TITLE</name><trkseg>
                <trkpt lat="47.7201" lon="12.8352"/>
                <trkpt lat="47.7213" lon="12.8371"/>
                <trkpt lat="47.7226" lon="12.8390"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent()
    }
}
