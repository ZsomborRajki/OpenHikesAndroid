package app.openhikes

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.test.ExperimentalTestApi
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
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.zip.ZipInputStream
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * *Share* on a hike hands its GPX file, or its archive with photographs, to Android's share sheet
 * as a read-only `content:` URI another app can open, typed and named for what it is.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = HiltTestApplication::class, qualifiers = "w411dp-h891dp-port")
class HikeShareJourneyTest {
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
    fun sharingTheGpxHandsAnotherAppAReadOnlyFileNamedForTheHike() {
        // OpenHikes opens GPX files shared to it, yet never offers itself its own hike.
        val ownGpxTarget = ComponentName(context, MainActivity::class.java)
        shadowOf(context.packageManager).addIntentFilterForActivity(
            ownGpxTarget,
            IntentFilter(Intent.ACTION_SEND).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataType(GPX_MIME)
            }
        )
        ActivityScenario.launch<MainActivity>(seededHikeIntent(photoCount = 0)).use { scenario ->
            openSeededHike()
            // 8 bytes and 8 graphemes, then 60 flags of 8 bytes each, two code points apiece.
            val longTitle = "Rundweg " + AUSTRIAN_FLAG.repeat(60)
            runBlocking { hikeRepository.renameHike(hikeRepository.hikes.first().single().id, longTitle) }
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText(longTitle),
                WAIT_TIMEOUT_MILLIS
            )

            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SHARE_GPX_BUTTON)
            val chooser = awaitStartedActivity(scenario)

            assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
            assertThat(chooser.excludedComponents()).contains(ownGpxTarget)
            val send = sentIntent(chooser)
            val uri = sharedUri(send, chooser)
            assertThat(send.type).isEqualTo(GPX_MIME)
            assertThat(send.clipData?.description?.getMimeType(0)).isEqualTo(GPX_MIME)
            assertThat(context.contentResolver.getType(uri)).isEqualTo(GPX_MIME)

            // The name keeps whole flags only, within 255 UTF-8 bytes: 8 + 29 × 8 + the date.
            val displayName = displayName(uri)
            assertThat(displayName).matches("Rundweg (\\Q$AUSTRIAN_FLAG\\E){29}-\\d{4}-\\d{2}-\\d{2}\\.gpx")
            assertThat(displayName.toByteArray(Charsets.UTF_8).size).isAtMost(MAX_FILE_NAME_BYTES)
            assertThat(uri.lastPathSegment).isEqualTo(displayName)

            val gpx = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
            assertThat(gpx).startsWith("<?xml")
            assertThat(gpx).contains("<name>$longTitle</name>")
            assertThat(gpx).contains("<trkpt")
        }
    }

    @Test
    fun sharingWithPhotosHandsAnotherAppTheArchive() {
        ActivityScenario.launch<MainActivity>(seededHikeIntent(photoCount = 1)).use { scenario ->
            openSeededHike()

            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SHARE_ARCHIVE_BUTTON)
            val chooser = awaitStartedActivity(scenario)

            assertThat(chooser.excludedComponents()).isEmpty()
            val send = sentIntent(chooser)
            val uri = sharedUri(send, chooser)
            assertThat(send.type).isEqualTo(ZIP_MIME)
            assertThat(context.contentResolver.getType(uri)).isEqualTo(ZIP_MIME)
            val title = Regex.escape(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            assertThat(displayName(uri)).matches("$title-\\d{4}-\\d{2}-\\d{2}\\.zip")

            val entries = mutableListOf<String>()
            ZipInputStream(context.contentResolver.openInputStream(uri)!!).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    entries += entry.name
                    entry = zip.nextEntry
                }
            }
            assertThat(entries.any { it.endsWith(".gpx") }).isTrue()
            assertThat(entries.any { it.endsWith("/Photos/photo-1.jpeg") }).isTrue()
        }
    }

    private fun openSeededHike() {
        composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)
    }

    private fun chooseFromShareMenu(scenario: ActivityScenario<MainActivity>, itemTag: String) {
        scenario.onActivity { shadowOf(it).clearNextStartedActivities() }
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("actions")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_MENU_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(itemTag), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithTag(itemTag).performClick()
    }

    private fun awaitStartedActivity(scenario: ActivityScenario<MainActivity>): Intent {
        var started: Intent? = null
        composeRule.waitUntil(WAIT_TIMEOUT_MILLIS) {
            ShadowLooper.idleMainLooper()
            scenario.onActivity { started = shadowOf(it).peekNextStartedActivity() }
            started != null
        }
        return checkNotNull(started)
    }

    private fun sentIntent(chooser: Intent): Intent =
        checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))

    /** The file's URI, granted read-only on both intents, and never a `file:` path. */
    private fun sharedUri(send: Intent, chooser: Intent): Uri {
        assertThat(send.action).isEqualTo(Intent.ACTION_SEND)
        val uri = checkNotNull(send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertThat(uri.scheme).isEqualTo("content")
        assertThat(uri.authority).isEqualTo("${context.packageName}.fileprovider")
        assertThat(send.clipData?.getItemAt(0)?.uri).isEqualTo(uri)
        for (intent in listOf(send, chooser)) {
            assertThat(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
            assertThat(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION).isEqualTo(0)
            assertThat(intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION).isEqualTo(0)
        }
        return uri
    }

    private fun displayName(uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            cursor.getString(0)
        }

    private fun Intent.excludedComponents(): List<ComponentName> =
        getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)?.toList().orEmpty()

    private fun seededHikeIntent(photoCount: Int): Intent = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        putExtra(LaunchConfigReader.EXTRA_SEED_PHOTO_COUNT, photoCount.toString())
    }

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = 10_000L
        const val GPX_MIME = "application/gpx+xml"
        const val ZIP_MIME = "application/zip"
        const val AUSTRIAN_FLAG = "🇦🇹"
        const val MAX_FILE_NAME_BYTES = 255
    }
}
