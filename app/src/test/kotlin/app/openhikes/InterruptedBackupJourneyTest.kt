package app.openhikes

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.backup.LibraryTransferRecord
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A launch after one that ended while it backed the library up: the hiker hears of it over the map,
 * from what that launch left on disk, and once.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class InterruptedBackupJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val record: File
        get() = File(context.noBackupFilesDir, "library_transfer.json")

    @Before
    fun setUp() = hiltRule.inject()

    @After
    fun tearDown() = runBlocking {
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun theHikerHearsOverTheMapThatTheLastBackupDidNotFinish() {
        leaveACutOffBackup()

        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            composeRule.waitUntilExactlyOneExists(dismissButton, JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithText(
                "If “My Hikes.zip” is still there, it may be incomplete.",
                substring = true
            ).assertExists()

            composeRule.onNodeWithTag(LibraryStorageTestTags.INTERRUPTED_TRANSFER_DISMISS).performClick()

            composeRule.waitUntilDoesNotExist(dismissButton, JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilMainLooperShows { !record.exists() }
        }
    }

    /** A start from the Quick Settings tile or a shortcut needs no tap on the map under the message. */
    @Test
    fun aRecordingThatNeverBeganIsSaidFirstAndTheBackupAfterIt() {
        leaveACutOffBackup()
        makeEveryStartFail()

        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            composeRule.waitUntilExactlyOneExists(dismissButton, JOURNEY_WAIT_MILLIS)
            runBlocking { recordingController.start() }

            composeRule.waitUntilExactlyOneExists(lostStart, JOURNEY_WAIT_MILLIS)
            composeRule.onNode(dismissButton).assertDoesNotExist()
            composeRule.onNodeWithText("OK").performClick()

            composeRule.waitUntilExactlyOneExists(dismissButton, JOURNEY_WAIT_MILLIS)
            composeRule.onNode(lostStart).assertDoesNotExist()
            assertThat(record.exists()).isTrue()
        }
    }

    private fun leaveACutOffBackup() {
        val document = serveDocument("content://com.example.cloud.documents/document/7") { byteArrayOf(1, 2, 3) }
        record.writeText(
            LibraryTransferRecord(
                LibraryTransferRecord.Backup(
                    uri = document.toString(),
                    name = "My Hikes.zip",
                    replacesFile = false,
                    stage = LibraryTransferRecord.Stage.WRITING
                )
            ).encode()
        )
    }

    /** No session can be written into a folder that is a file. */
    private fun makeEveryStartFail() {
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        journalDir.deleteRecursively()
        journalDir.writeText("")
    }

    private fun launchIntent(): Intent = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
    }

    private companion object {
        val dismissButton = hasTestTag(LibraryStorageTestTags.INTERRUPTED_TRANSFER_DISMISS)
        val lostStart = hasTestTag(OpenHikesTestTags.WALK_START_REFUSED_DIALOG)
    }
}
