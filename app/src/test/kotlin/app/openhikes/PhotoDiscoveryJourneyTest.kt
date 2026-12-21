package app.openhikes

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.PhotoMetadataCodec
import app.openhikes.core.data.SeededPhotoGenerator
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.ZoneOffset
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoDiscoveryJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @get:Rule(order = 2)
    val tempFolder = TemporaryFolder()

    @Inject
    lateinit var hikeRepository: HikeRepository

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun pickerCancellationThenSelectedPhotosPreviewAndAttachOnce() {
        ActivityScenario.launch<MainActivity>(discoveryIntent(seedHike = true)).use { scenario ->
            openDiscovery(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            waitFor(OpenHikesTestTags.PHOTO_DISCOVERY_CHOOSE)
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_ADD_BUTTON).assertDoesNotExist()
            scenario.answerPicker(emptyList())
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_CHOOSE).assertIsDisplayed()

            val missing = Uri.parse("content://media/picker/0/com.android.providers.media.photopicker/media/99")
            shadowOf(context.contentResolver).registerInputStreamSupplier(missing) {
                throw SecurityException("revoked")
            }
            val chosen = registerPhoto(42)
            scenario.answerPicker(listOf(missing, chosen))

            waitFor(OpenHikesTestTags.PHOTO_DISCOVERY_GRID)
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_PICK_FAILED).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.discoveredPhoto(0)).assertIsSelected()
            composeRule.onNodeWithTag(OpenHikesTestTags.discoveredPhoto(1)).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_SELECT_ALL_BUTTON).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_ADD_BUTTON).assertIsNotEnabled()
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_SELECT_ALL_BUTTON).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_ADD_BUTTON).assertIsEnabled().performClick()

            waitFor(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("photos")
            waitFor(OpenHikesTestTags.HIKE_PHOTO_STRIP)

            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_BUTTON).performClick()
            waitFor(OpenHikesTestTags.PHOTO_DISCOVERY_CHOOSE)
            scenario.answerPicker(listOf(chosen))
            waitFor(OpenHikesTestTags.PHOTO_DISCOVERY_EMPTY)
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_ADD_BUTTON).assertDoesNotExist()
        }
    }

    @Test
    fun previewSelectionSurvivesRotation() {
        ActivityScenario.launch<MainActivity>(discoveryIntent(seedHike = true)).use { scenario ->
            openDiscovery(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            waitFor(OpenHikesTestTags.PHOTO_DISCOVERY_CHOOSE)
            scenario.answerPicker(listOf(registerPhoto(42), registerPhoto(43)))
            waitFor(OpenHikesTestTags.PHOTO_DISCOVERY_GRID)
            composeRule.onNodeWithTag(OpenHikesTestTags.discoveredPhoto(0)).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.discoveredPhoto(0)).assertIsNotSelected()

            RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
            scenario.recreate()
            waitFor(OpenHikesTestTags.PHOTO_DISCOVERY_GRID)
            composeRule.onNodeWithTag(OpenHikesTestTags.discoveredPhoto(0)).assertIsNotSelected()
            composeRule.onNodeWithTag(OpenHikesTestTags.discoveredPhoto(1)).assertIsSelected()
        }
    }

    @Test
    fun untimedDrawnTrailOffersAnExplanationAndKeepsManualAddOnTheHike() {
        ActivityScenario.launch<MainActivity>(discoveryIntent(seedHike = false)).use {
            val title = "Untimed Ridge Sketch"
            runBlocking {
                hikeRepository.saveDrawnTrail(
                    title = title,
                    distanceMeters = 900.0,
                    route = listOf(RouteCoordinate(47.7184, 12.8317), RouteCoordinate(47.7210, 12.8330)),
                    madeOnEpochMillis = 1_750_000_000_000L
                )
            }
            openDiscovery(title)
            waitFor(OpenHikesTestTags.PHOTO_DISCOVERY_UNSUPPORTED)
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_PICK_BUTTON).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_DONE_BUTTON).performClick()
            waitFor(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("photos")
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_PHOTO_LIBRARY_BUTTON).assertIsDisplayed()
        }
    }

    private fun openDiscovery(title: String) {
        composeRule.waitUntilAtLeastOneExists(hasText(title), timeoutMillis = JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithText(title).performClick()
        waitFor(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("photos")
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_BUTTON).performClick()
    }

    private fun ActivityScenario<MainActivity>.answerPicker(uris: List<Uri>) {
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_PICK_BUTTON).performClick()
        composeRule.waitForIdle()
        onActivity { activity ->
            val shadow = shadowOf(activity)
            val request = checkNotNull(shadow.nextStartedActivityForResult)
            assertThat(request.intent.action).isEqualTo(MediaStore.ACTION_PICK_IMAGES)
            assertThat(request.intent.type).isEqualTo("image/*")
            if (uris.isEmpty()) {
                shadow.receiveResult(request.intent, Activity.RESULT_CANCELED, Intent())
            } else {
                val clip = ClipData.newRawUri(null, uris.first())
                uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                shadow.receiveResult(request.intent, Activity.RESULT_OK, Intent().apply { clipData = clip })
            }
        }
    }

    private fun registerPhoto(row: Int): Uri {
        val uri = Uri.parse("content://media/picker/0/com.android.providers.media.photopicker/media/$row")
        val captured = Instant.parse("2026-01-01T00:00:00Z").plusSeconds(row.toLong()).toEpochMilli()
        val file = tempFolder.newFile().apply { writeBytes(SeededPhotoGenerator.generateJpeg(row)) }
        check(PhotoMetadataCodec.stampCaptureMetadata(file, captured, null, ZoneOffset.ofHours(-8)))
        val bytes = file.readBytes()
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
        return uri
    }

    private fun waitFor(tag: String) {
        composeRule.waitUntilExactlyOneExists(hasTestTag(tag), timeoutMillis = JOURNEY_WAIT_MILLIS)
    }

    private fun discoveryIntent(seedHike: Boolean): Intent = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        if (seedHike) putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
    }
}
