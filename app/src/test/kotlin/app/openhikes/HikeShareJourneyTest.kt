package app.openhikes

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.height
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.common.links.SharedHikeDocument
import app.openhikes.core.common.links.SharedHikeDocumentRead
import app.openhikes.core.common.photos.HikeArchiveLimits
import app.openhikes.core.data.HikePhotoStore
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.HikeLinkAnswer
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.testing.FakeHikeLinkPublisher
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FileProviderRootsRule
import app.openhikes.core.testing.parseSingle
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.hikes.R as HikesR
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipInputStream
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * *Share* on a hike hands its GPX file, or its archive with photographs, to Android's share sheet
 * as a read-only `content:` URI another app can open, typed and named for what it is, or a link to
 * the hike on openhikes.app, which *Stop Sharing Link* takes back.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HikeShareJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @get:Rule(order = 2)
    val fileProviderRoots = FileProviderRootsRule()

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var photoStore: HikePhotoStore

    @Inject
    lateinit var site: FakeHikeLinkPublisher

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun sharingHandsAnotherAppTheGpxOrTheArchiveAsAReadOnlyFileNamedForTheHike() {
        // OpenHikes opens GPX files shared to it, yet never offers itself its own hike.
        val ownGpxTarget = ComponentName(context, MainActivity::class.java)
        shadowOf(context.packageManager).addIntentFilterForActivity(
            ownGpxTarget,
            IntentFilter(Intent.ACTION_SEND).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataType(GPX_MIME)
            }
        )
        ActivityScenario.launch<MainActivity>(seededHikeIntent(photoCount = 1)).use { scenario ->
            openSeededHike()
            // 8 bytes and 8 graphemes, then 60 flags of 8 bytes each, two code points apiece.
            val longTitle = "Rundweg " + AUSTRIAN_FLAG.repeat(60)
            runBlocking { hikeRepository.renameHike(hikeRepository.hikes.first().single().id, longTitle) }
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText(longTitle),
                WAIT_TIMEOUT_MILLIS
            )

            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SHARE_GPX_BUTTON)
            val gpxChooser = awaitStartedActivity(scenario)

            assertThat(gpxChooser.action).isEqualTo(Intent.ACTION_CHOOSER)
            assertThat(gpxChooser.excludedComponents()).contains(ownGpxTarget)
            val gpxSend = sentIntent(gpxChooser)
            val gpxUri = sharedUri(gpxSend, gpxChooser)
            assertThat(gpxSend.type).isEqualTo(GPX_MIME)
            assertThat(gpxSend.clipData?.description?.getMimeType(0)).isEqualTo(GPX_MIME)
            assertThat(context.contentResolver.getType(gpxUri)).isEqualTo(GPX_MIME)

            // The name keeps whole flags only, within 255 UTF-8 bytes: 8 + 29 × 8 + the date.
            val gpxName = displayName(gpxUri)
            assertThat(gpxName).matches("Rundweg (\\Q$AUSTRIAN_FLAG\\E){29}$DATED_SUFFIX\\.gpx")
            assertThat(gpxName.toByteArray(Charsets.UTF_8).size).isAtMost(MAX_FILE_NAME_BYTES)
            assertThat(gpxUri.lastPathSegment).isEqualTo(gpxName)

            val gpx = context.contentResolver.openInputStream(gpxUri)!!.use { it.readBytes().decodeToString() }
            assertThat(gpx).startsWith("<?xml")
            assertThat(gpx).contains("<name>$longTitle</name>")
            assertThat(gpx).contains("<trkpt")

            // The same hike with its photographs, as an archive no mapping app is offered.
            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SHARE_ARCHIVE_BUTTON)
            val zipChooser = awaitStartedActivity(scenario)

            assertThat(zipChooser.excludedComponents()).isEmpty()
            val zipSend = sentIntent(zipChooser)
            val zipUri = sharedUri(zipSend, zipChooser)
            assertThat(zipSend.type).isEqualTo(ZIP_MIME)
            assertThat(context.contentResolver.getType(zipUri)).isEqualTo(ZIP_MIME)
            assertThat(displayName(zipUri)).matches("Rundweg (\\Q$AUSTRIAN_FLAG\\E){29}$DATED_SUFFIX\\.zip")

            val entries = mutableListOf<String>()
            ZipInputStream(context.contentResolver.openInputStream(zipUri)!!).use { zip ->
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

    @Test
    fun overLimitArchiveShowsActionableErrorBeforeSaveOrShareWithoutLeavingFilesOrAlteringHike() {
        ActivityScenario.launch<MainActivity>(seededHikeIntent(photoCount = 1)).use { scenario ->
            openSeededHike()
            val photo = awaitSeededPhotos(count = 1).single()
            val hike = runBlocking {
                val id = hikeRepository.hikes.first().single().id
                hikeRepository.observeHike(id).first()!!
            }
            val photoFile = checkNotNull(runBlocking { photoStore.originalFile(photo) })
            RandomAccessFile(photoFile, "rw").use {
                it.setLength(HikeArchiveLimits.STANDARD_MAX_PHOTO_BYTES + 1L)
            }

            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SHARE_ARCHIVE_BUTTON)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_ACTION_ERROR), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithText(context.getString(HikesR.string.hikes_archive_too_large_error)).assertExists()
            scenario.onActivity { assertThat(shadowOf(it).peekNextStartedActivity()).isNull() }
            assertThat(File(context.cacheDir, SHARED_HIKES_DIR).walk().filter { it.isFile }.toList())
                .isEmpty()

            composeRule.onNodeWithText(context.getString(HikesR.string.hikes_error_dismiss)).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_ACTION_ERROR), WAIT_TIMEOUT_MILLIS)

            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SAVE_ARCHIVE_BUTTON)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_ACTION_ERROR), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithText(context.getString(HikesR.string.hikes_archive_too_large_error)).assertExists()
            scenario.onActivity { assertThat(shadowOf(it).peekNextStartedActivity()).isNull() }

            val preserved = runBlocking { hikeRepository.observeHike(hike.id).first()!! }
            assertThat(preserved.route).hasSize(hike.route.size)
            assertThat(preserved.photos.map { it.id }).containsExactly(photo.id)
            assertThat(runBlocking { hikeRepository.hasPhotoFile(photo) }).isTrue()

            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SHARE_GPX_BUTTON)
            val gpxChooser = awaitStartedActivity(scenario)
            assertThat(gpxChooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        }
    }

    @Test
    @Config(qualifiers = "+de")
    fun sharingWithAnOriginalGoneSaysHowManyAreMissingAndSharesOnlyWhatIsLeftOnceTheHikerAgrees() {
        ActivityScenario.launch<MainActivity>(seededHikeIntent(photoCount = 2)).use { scenario ->
            openSeededHike()
            val photos = awaitSeededPhotos(count = 2)
            assertThat(photos).hasSize(2)
            checkNotNull(runBlocking { photoStore.originalFile(photos[1]) }).delete()

            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SHARE_ARCHIVE_BUTTON)
            awaitPartialPrompt(confirmLabelRes = HikesR.plurals.hike_archive_partial_share_confirm)
            scenario.onActivity { assertThat(shadowOf(it).peekNextStartedActivity()).isNull() }
            assertThat(sharedFiles()).isEmpty()

            // Cancel hands nothing off and leaves nothing behind.
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_CANCEL_BUTTON).performClick()
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            scenario.onActivity { assertThat(shadowOf(it).peekNextStartedActivity()).isNull() }
            assertThat(sharedFiles()).isEmpty()

            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SHARE_ARCHIVE_BUTTON)
            awaitPartialPrompt(confirmLabelRes = HikesR.plurals.hike_archive_partial_share_confirm)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_CONFIRM_BUTTON).performClick()
            val chooser = awaitStartedActivity(scenario)
            val zipUri = sharedUri(sentIntent(chooser), chooser)
            val entries = context.contentResolver.openInputStream(zipUri)!!.use { zipEntryNames(it.readBytes()) }
            assertThat(entries.filter { it.endsWith(".gpx") }).hasSize(1)
            assertThat(entries.filter { "/Photos/" in it }).hasSize(1)
        }
    }

    @Test
    fun savingGpxUsesTheHikeShownWhenFilesOpened() {
        ActivityScenario.launch<MainActivity>(seededHikeIntent(photoCount = 0)).use { scenario ->
            openSeededHike()
            val hike = runBlocking { hikeRepository.hikes.first().single() }
            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_EXPORT_GPX_BUTTON)
            val picker = awaitSavePicker(scenario)
            assertThat(picker.type).isEqualTo(GPX_MIME)
            assertThat(picker.getStringExtra(Intent.EXTRA_TITLE)).startsWith(hike.displayTitle)

            runBlocking { hikeRepository.renameHike(hike.id, "Renamed after Files opened").getOrThrow() }
            val destination = File(context.filesDir, "exports/hike.gpx").apply {
                parentFile!!.mkdirs()
                writeText("old file".repeat(1_000))
            }
            scenario.answerSavePicker(Uri.fromFile(destination))
            awaitSaveSuccess()

            val parsed = (GpxParser.parseSingle(destination.readBytes()) as GpxParseResult.Success).value
            assertThat(parsed.name).isEqualTo(hike.displayTitle)
            assertThat(destination.readText()).endsWith("</gpx>\n")
            scenario.onActivity { assertThat(shadowOf(it).peekNextStartedActivity()).isNull() }
        }
    }

    @Test
    fun restoredHikeDetailFinishesTheGpxSaveOpenInFiles() {
        val intent = seededHikeIntent(photoCount = 0)
        val first = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        openSeededHike()
        chooseFromShareMenu(OpenHikesTestTags.HIKE_EXPORT_GPX_BUTTON)
        val shadow = shadowOf(first.get())
        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { shadow.peekNextStartedActivity() != null }
        val picker = checkNotNull(shadow.nextStartedActivityForResult)
        assertThat(picker.intent.action).isEqualTo(Intent.ACTION_CREATE_DOCUMENT)
        shadow.clearNextStartedActivities()

        val saved = Bundle()
        first.pause().stop().saveInstanceState(saved).destroy()
        Robolectric.buildActivity(MainActivity::class.java, intent).setup(saved).use { restored ->
            val activity = restored.get()
            val destination = File(context.filesDir, "restored.gpx")
            activity.activityResultRegistry.dispatchResult(
                picker.requestCode,
                Activity.RESULT_OK,
                Intent().setData(Uri.fromFile(destination))
            )
            awaitSaveSuccess()

            val parsed = (GpxParser.parseSingle(destination.readBytes()) as GpxParseResult.Success).value
            assertThat(parsed.name).isEqualTo(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            assertThat(shadowOf(activity).peekNextStartedActivity()).isNull()
        }
    }

    @Test
    fun savingWhileAnOriginalGoesAsksAgainKeepsTheOldCopyAndSavesEverythingOnceItIsBack() {
        ActivityScenario.launch<MainActivity>(seededHikeIntent(photoCount = 2)).use { scenario ->
            openSeededHike()
            val photos = awaitSeededPhotos(count = 2)
            val destination = File(context.filesDir, "exports/hike.zip").apply {
                parentFile!!.mkdirs()
                writeBytes(PREVIOUS_COPY)
            }
            val destinationUri = Uri.fromFile(destination)

            // Every original is there, so Files opens straight away; one goes while it is open.
            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SAVE_ARCHIVE_BUTTON)
            awaitSavePicker(scenario)
            val goneFile = checkNotNull(runBlocking { photoStore.originalFile(photos[1]) })
            val goneBytes = goneFile.readBytes()
            assertThat(goneFile.delete()).isTrue()
            scenario.answerSavePicker(destinationUri)

            awaitPartialPrompt(confirmLabelRes = HikesR.plurals.hike_archive_partial_save_confirm)
            assertThat(destination.readBytes()).isEqualTo(PREVIOUS_COPY)
            composeRule.onNodeWithText(context.getString(HikesR.string.hikes_export_success_message))
                .assertDoesNotExist()

            // Keeping what is there asks for a destination again and saves the one photo left.
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_CONFIRM_BUTTON).performClick()
            awaitSavePicker(scenario)
            scenario.answerSavePicker(destinationUri)
            awaitSaveSuccess()
            assertThat(zipEntryNames(destination.readBytes()).filter { "/Photos/" in it }).hasSize(1)

            // With the original back, Save opens Files without asking and writes both photos.
            goneFile.writeBytes(goneBytes)
            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SAVE_ARCHIVE_BUTTON)
            awaitSavePicker(scenario)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_DIALOG).assertDoesNotExist()
            scenario.answerSavePicker(destinationUri)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                runCatching { zipEntryNames(destination.readBytes()).count { "/Photos/" in it } }.getOrNull() == 2
            }
            awaitSaveSuccess()
        }
    }

    @Test
    fun savingWithEveryOriginalGoneOffersTheGpxInsteadOfAZipWithoutPhotos() {
        ActivityScenario.launch<MainActivity>(seededHikeIntent(photoCount = 2)).use { scenario ->
            openSeededHike()
            awaitSeededPhotos(count = 2).forEach { photo ->
                checkNotNull(runBlocking { photoStore.originalFile(photo) }).delete()
            }

            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SAVE_ARCHIVE_BUTTON)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithText(context.getString(HikesR.string.hike_archive_no_photos_save_body))
                .assertExists()
            scenario.onActivity { assertThat(shadowOf(it).peekNextStartedActivity()).isNull() }

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_CONFIRM_BUTTON)
                .assertTextEquals(context.getString(HikesR.string.hike_detail_save_gpx))
                .performClick()
            val picker = awaitSavePicker(scenario)
            assertThat(picker.type).isEqualTo(GPX_MIME)
            assertThat(picker.getStringExtra(Intent.EXTRA_TITLE)).endsWith(".gpx")
        }
    }

    @Test
    fun reopeningOfflineShowsPendingRemovalAtPeekAndRetriesWithoutRaisingTheSheet() = retryAtPeek()

    @Test
    @Config(fontScale = 2f)
    fun reopeningOfflineKeepsTheWarningReachableAtDoubleTextSize() = retryAtPeek()

    private fun retryAtPeek() {
        val first = seededHikeIntent(photoCount = 0).apply { removeExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET) }
        ActivityScenario.launch<MainActivity>(first).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SHEET_DRAG_HANDLE), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
            openSeededHike()
            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SHARE_LINK_BUTTON)
            awaitStartedActivity(scenario)
            site.refusal = HikeLinkAnswer.OFFLINE
            runBlocking { hikeRepository.deleteHike(hikeRepository.hikes.first().single().id).getOrThrow() }
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { site.requestCount >= 2 }
        }
        val reopen = seededHikeIntent(photoCount = 0).apply {
            removeExtra(LaunchConfigReader.EXTRA_IMPORT_GPX)
            removeExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET)
        }
        ActivityScenario.launch<MainActivity>(reopen).use {
            // Wait for the automatic foreground retry before restoring connectivity.
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { site.requestCount >= 3 }
            val tag = OpenHikesTestTags.HIKE_LINK_WARNING_BUTTON
            composeRule.waitUntilExactlyOneExists(hasTestTag(tag), WAIT_TIMEOUT_MILLIS)
            val sheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET)
            val peek = sheet.getBoundsInRoot()
            // The sheet is laid out at full height and translated below the viewport. Lowered, it shows
            // far less than half height does.
            val bottom = composeRule.onRoot().getBoundsInRoot().bottom
            assertThat((bottom - peek.top).value).isLessThan(bottom.value / 3)
            val warning = composeRule.onNodeWithTag(tag)
            val message = context.getString(HikesR.string.hike_link_pending)
            warning.assertIsDisplayed().assertContentDescriptionEquals(message)
            assertThat(warning.getBoundsInRoot().height.value).isAtLeast(48f)
            assertThat(warning.getBoundsInRoot().bottom.value).isAtMost(bottom.value)
            warning.performClick()
            composeRule.onNode(hasText(message) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            assertThat(site.open).hasSize(1)

            site.refusal = null
            val retry = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LINK_DIALOG_RETRY_BUTTON)
            retry.assertIsDisplayed().performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(tag), WAIT_TIMEOUT_MILLIS)
            retry.assertDoesNotExist()
            assertThat(site.open).isEmpty()
            assertThat(sheet.getBoundsInRoot()).isEqualTo(peek)
        }
    }

    @Test
    fun aLinkToTheHikeGoesToTheShareSheetAndIsGoneOnceItIsStopped() {
        ActivityScenario.launch<MainActivity>(seededHikeIntent(photoCount = 0)).use { scenario ->
            openSeededHike()
            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_SHARE_LINK_BUTTON)
            val chooser = awaitStartedActivity(scenario)

            assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
            val send = sentIntent(chooser)
            assertThat(send.type).isEqualTo("text/plain")
            val (link, document) = site.open.entries.single()
            assertThat(send.getStringExtra(Intent.EXTRA_TEXT)).isEqualTo(link.url)
            // What the site was sent is what the app itself opens such a link from.
            val hike = runBlocking { hikeRepository.hikes.first().single() }
            val read = SharedHikeDocument.read(document) as SharedHikeDocumentRead.Read
            assertThat(read.hike.title).isEqualTo(hike.displayTitle)

            chooseFromShareMenu(scenario, OpenHikesTestTags.HIKE_STOP_LINK_BUTTON)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_LINK_STOP_CONFIRM_BUTTON),
                WAIT_TIMEOUT_MILLIS
            )
            assertThat(site.stopped).isEmpty()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LINK_STOP_CONFIRM_BUTTON).performClick()
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { site.stopped == setOf(link) }
            assertThat(site.open).isEmpty()
        }
    }

    /** The seeded photos once all [count] are there: the launch adds them one by one, after the hike is listed. */
    private fun awaitSeededPhotos(count: Int): List<HikePhoto> {
        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { seededPhotos().size == count }
        return seededPhotos()
    }

    private fun seededPhotos(): List<HikePhoto> = runBlocking {
        val id = hikeRepository.hikes.first().single().id
        hikeRepository.observeHike(id).first()!!.photos
    }

    /** The partial prompt, worded from the app's resources for one missing photo and one kept. */
    private fun awaitPartialPrompt(confirmLabelRes: Int) {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_DIALOG),
            WAIT_TIMEOUT_MILLIS
        )
        val resources = context.resources
        composeRule.onNodeWithText(context.getString(HikesR.string.hike_archive_partial_dialog_title)).assertExists()
        composeRule.onNodeWithText(resources.getQuantityString(HikesR.plurals.hike_archive_partial_dialog_body, 1, 1))
            .assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_CONFIRM_BUTTON)
            .assertTextEquals(resources.getQuantityString(confirmLabelRes, 1, 1))
    }

    private fun awaitSavePicker(scenario: ActivityScenario<MainActivity>): Intent {
        val picker = awaitStartedActivity(scenario)
        assertThat(picker.action).isEqualTo(Intent.ACTION_CREATE_DOCUMENT)
        return picker
    }

    private fun awaitSaveSuccess() {
        composeRule.waitUntilExactlyOneExists(
            hasText(context.getString(HikesR.string.hikes_export_success_message)),
            WAIT_TIMEOUT_MILLIS
        )
    }

    /** Answers the Save picker the archive's Save opened with [uri], the way the system does. */
    private fun ActivityScenario<MainActivity>.answerSavePicker(uri: Uri) {
        onActivity { activity ->
            val shadow = shadowOf(activity)
            val request = checkNotNull(shadow.nextStartedActivityForResult) { "Save opened no picker" }
            assertThat(request.intent.action).isEqualTo(Intent.ACTION_CREATE_DOCUMENT)
            shadow.receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(uri))
            shadow.clearNextStartedActivities()
        }
    }

    private fun sharedFiles(): List<File> = File(context.cacheDir, SHARED_HIKES_DIR).walk().filter {
        it.isFile
    }.toList()

    private fun zipEntryNames(bytes: ByteArray): List<String> {
        val entries = mutableListOf<String>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                entries += entry.name
                entry = zip.nextEntry
            }
        }
        return entries
    }

    private fun openSeededHike() {
        composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)
    }

    private fun chooseFromShareMenu(scenario: ActivityScenario<MainActivity>, itemTag: String) {
        scenario.onActivity { shadowOf(it).clearNextStartedActivities() }
        chooseFromShareMenu(itemTag)
    }

    private fun chooseFromShareMenu(itemTag: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("actions")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_MENU_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(itemTag), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithTag(itemTag).performClick()
    }

    private fun awaitStartedActivity(scenario: ActivityScenario<MainActivity>): Intent {
        var started: Intent? = null
        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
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
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
        const val GPX_MIME = "application/gpx+xml"
        const val ZIP_MIME = "application/zip"
        const val AUSTRIAN_FLAG = "\uD83C\uDDE6\uD83C\uDDF9"
        const val DATED_SUFFIX = "-\\d{4}-\\d{2}-\\d{2}"
        const val MAX_FILE_NAME_BYTES = 255
        const val SHARED_HIKES_DIR = "shared_hikes"
        val PREVIOUS_COPY = "a complete copy saved earlier".toByteArray()
    }
}
