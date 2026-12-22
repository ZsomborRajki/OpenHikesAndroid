package app.openhikes

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.testing.android.FileProviderRootsRule
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * *Share* on a photo, in Community or in a saved hike's gallery, hands the app the hiker picks a
 * read-only copy of its own, named and typed for what it is, that stays readable after the
 * hiker leaves the screen it came from and its original is gone.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class PhotoShareJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @get:Rule(order = 2)
    val fileProviderRoots = FileProviderRootsRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var communitySessionStore: CommunitySessionStore

    @Inject
    lateinit var hikeRepository: HikeRepository

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
        File(context.cacheDir, SHARED_PHOTOS_DIR).deleteRecursively()
    }

    @After
    fun tearDown() {
        communitySessionStore.stopBrowsing()
    }

    @Test
    fun aCommunityPhotoSharedTwiceStaysReadableAfterTheHikerLeavesCommunity() {
        ActivityScenario.launch<MainActivity>(communityIntent()).use { scenario ->
            val loopId = CommunityIdentity.curated(4_811_001L)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.communityHikeRow(loopId)),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(loopId)).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.communityPhotoTile(0)),
                JOURNEY_WAIT_MILLIS
            )
            waitUntilCondition { communitySessionStore.photosForOwner(loopId).size == 3 }
            val photo = communitySessionStore.photosForOwner(loopId).first()
            val download = File(checkNotNull(photo.localFilePath))
            val original = download.readBytes()
            // The download itself is never served to another app.
            assertThat(runCatching { FileProvider.getUriForFile(context, authority, download) }.isFailure)
                .isTrue()

            composeRule.onNodeWithTag(OpenHikesTestTags.communityPhotoTile(0)).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER),
                JOURNEY_WAIT_MILLIS
            )
            val first = shareFromViewer(scenario)
            val second = shareFromViewer(scenario)

            for (shared in listOf(first, second)) {
                assertThat(shared.send.type).isEqualTo(JPEG_MIME)
                assertThat(context.contentResolver.getType(shared.uri)).isEqualTo(JPEG_MIME)
                assertThat(shared.text).isEqualTo(creditOf(photo.credit))
                assertThat(displayName(shared.uri)).endsWith(".jpeg")
                assertThat(shared.uri.lastPathSegment).isEqualTo(displayName(shared.uri))
            }
            assertThat(second.uri).isNotEqualTo(first.uri)
            assertThat(displayName(second.uri)).isEqualTo(displayName(first.uri))

            // Leaving the gallery and the preview deletes the download, perhaps before the app the
            // hiker picked has read the photo.
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.COMMUNITY_PREVIEW_BACK),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PREVIEW_BACK).performClick()
            waitUntilCondition { !download.exists() }

            assertThat(read(first.uri)).isEqualTo(original)
            assertThat(read(second.uri)).isEqualTo(original)
        }
    }

    @Test
    fun aGalleryPhotoGoesAsATypedNamedCopyThatOutlivesItsOriginal() {
        ActivityScenario.launch<MainActivity>(seededPhotoIntent()).use { scenario ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)
            waitUntilCondition { renderer.lastTrailPhotosOverlay.value?.pins?.size == 1 }
            val photoId = requireNotNull(renderer.lastTrailPhotosOverlay.value).pins.single().pin.photo.id
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("photos")
            // The strip can show the photo a moment after the map shows its pin.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.hikePhotoTile(photoId)),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.hikePhotoTile(photoId)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_SHARE_BUTTON), JOURNEY_WAIT_MILLIS)
            val hike = runBlocking { hikeRepository.observeHike(hikeRepository.hikes.first().single().id).first()!! }
            val photo = hike.photos.single()
            val original = checkNotNull(runBlocking { hikeRepository.readPhotoBytes(photo) })

            val shared = shareFromViewer(scenario)

            assertThat(shared.send.type).isEqualTo(JPEG_MIME)
            assertThat(context.contentResolver.getType(shared.uri)).isEqualTo(JPEG_MIME)
            assertThat(displayName(shared.uri)).isEqualTo("${TestFixtures.THUMSEE_LOOP_FAST_TITLE}-1.jpeg")
            // The hiker's own photo goes with no credit and no Commons text.
            assertThat(shared.text).isNull()
            runBlocking { hikeRepository.removePhoto(hike.id, photo.id).getOrThrow() }
            assertThat(runBlocking { hikeRepository.hasPhotoFile(photo) }).isFalse()
            assertThat(read(shared.uri)).isEqualTo(original)
        }
    }

    @Test
    fun aCommunityPhotoSavedWithItsHikeGoesWithTheSameCreditFromTheHikesGallery() {
        ActivityScenario.launch<MainActivity>(communityIntent()).use { scenario ->
            val loopId = CommunityIdentity.curated(4_811_001L)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.communityHikeRow(loopId)),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(loopId)).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.communityPhotoTile(0)),
                JOURNEY_WAIT_MILLIS
            )
            waitUntilCondition { communitySessionStore.photosForOwner(loopId).size == 3 }
            val photo = communitySessionStore.photosForOwner(loopId).first()
            composeRule.onNodeWithTag(OpenHikesTestTags.communityPhotoTile(0)).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER),
                JOURNEY_WAIT_MILLIS
            )
            val fromCommunity = shareFromViewer(scenario)
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.COMMUNITY_IMPORT_TOOLBAR_BUTTON),
                JOURNEY_WAIT_MILLIS
            )

            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_IMPORT_TOOLBAR_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)
            var saved: HikePhoto? = null
            waitUntilCondition {
                saved = runBlocking {
                    hikeRepository.hikes.first().firstNotNullOfOrNull { summary ->
                        hikeRepository.observeHike(summary.id).first()?.photos
                            ?.firstOrNull { it.license?.sourceUrl == photo.credit.license.sourceUrl }
                    }
                }
                saved != null
            }
            val savedPhoto = checkNotNull(saved)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("photos")
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.hikePhotoTile(savedPhoto.id)),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.hikePhotoTile(savedPhoto.id)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_SHARE_BUTTON), JOURNEY_WAIT_MILLIS)
            val fromGallery = shareFromViewer(scenario)

            // Both viewers describe the same picture in the same words.
            assertThat(fromCommunity.text).isEqualTo(creditOf(photo.credit))
            assertThat(fromGallery.text).isEqualTo(fromCommunity.text)
        }
    }

    private class SharedPhoto(val send: Intent, val uri: Uri) {
        /** The message beside the picture, checked to be the same on the intent and its clip. */
        val text: String? = send.getStringExtra(Intent.EXTRA_TEXT)
    }

    /** Taps Share and returns what reached the share sheet: a `content:` URI granted read-only. */
    private fun shareFromViewer(scenario: ActivityScenario<MainActivity>): SharedPhoto {
        scenario.onActivity { shadowOf(it).clearNextStartedActivities() }
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_SHARE_BUTTON).performClick()
        var chooser: Intent? = null
        composeRule.waitUntil(JOURNEY_WAIT_MILLIS) {
            ShadowLooper.idleMainLooper()
            scenario.onActivity { chooser = shadowOf(it).peekNextStartedActivity() }
            chooser != null
        }
        val started = checkNotNull(chooser)
        assertThat(started.action).isEqualTo(Intent.ACTION_CHOOSER)
        val send = checkNotNull(started.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertThat(send.action).isEqualTo(Intent.ACTION_SEND)
        val uri = checkNotNull(send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertThat(uri.scheme).isEqualTo("content")
        assertThat(uri.authority).isEqualTo(authority)
        assertThat(uri.pathSegments.first()).isEqualTo(SHARED_PHOTOS_DIR)
        assertThat(send.clipData?.getItemAt(0)?.uri).isEqualTo(uri)
        assertThat(send.clipData?.getItemAt(0)?.text?.toString()).isEqualTo(send.getStringExtra(Intent.EXTRA_TEXT))
        assertThat(send.clipData?.description?.getMimeType(0)).isEqualTo(send.type)
        for (intent in listOf(send, started)) {
            assertThat(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
            assertThat(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION).isEqualTo(0)
            assertThat(intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION).isEqualTo(0)
        }
        return SharedPhoto(send = send, uri = uri)
    }

    /** The English credit a Commons photo goes out with: its words, its page, its license's link. */
    private fun creditOf(credit: CommonsPhotoCredit): String = listOfNotNull(
        "Photo by ${credit.author} · ${credit.license.name}",
        credit.license.sourceUrl,
        credit.license.url
    ).joinToString("\n")

    private fun read(uri: Uri): ByteArray = checkNotNull(context.contentResolver.openInputStream(uri)).use {
        it.readBytes()
    }

    private fun displayName(uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            cursor.getString(0)
        }

    private fun waitUntilCondition(condition: () -> Boolean) {
        composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
            ShadowLooper.idleMainLooper()
            condition()
        }
    }

    private val authority: String
        get() = "${context.packageName}.fileprovider"

    private fun communityIntent(): Intent = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, true)
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, true)
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, true)
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, true)
        putExtra(LaunchConfigReader.EXTRA_MAP_START, "47.7215,12.8250")
        putExtra(LaunchConfigReader.EXTRA_COMMUNITY, CommunityScenarios.COMMONS)
    }

    private fun seededPhotoIntent(): Intent = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        putExtra(LaunchConfigReader.EXTRA_SEED_PHOTO_COUNT, "1")
    }

    private companion object {
        const val SHARED_PHOTOS_DIR = "shared_photos"
        const val JPEG_MIME = "image/jpeg"
    }
}
