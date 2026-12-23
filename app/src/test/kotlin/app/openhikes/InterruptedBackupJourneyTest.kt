package app.openhikes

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
import app.openhikes.core.common.backup.LibraryArchiveManifest
import app.openhikes.core.common.backup.LibraryArchiveWriter
import app.openhikes.core.common.backup.LibraryTransferRecord
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() = hiltRule.inject()

    @Test
    fun theHikerHearsOverTheMapThatTheLastBackupDidNotFinish() {
        val record = File(context.noBackupFilesDir, "library_transfer.json")
        val document = serveDocument("content://com.example.cloud.documents/document/7") { cutOffBackup() }
        record.writeText(
            LibraryTransferRecord(
                LibraryTransferRecord.Backup(
                    uri = document.toString(),
                    createdAtEpochMillis = CREATED_AT,
                    name = "My Hikes.zip",
                    replacesFile = false,
                    stage = LibraryTransferRecord.Stage.WRITING
                )
            ).encode()
        )

        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            composeRule.waitUntilExactlyOneExists(dismissButton, JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithText("The incomplete file was removed.", substring = true).assertExists()

            composeRule.onNodeWithTag(LibraryStorageTestTags.INTERRUPTED_TRANSFER_DISMISS).performClick()

            composeRule.waitUntilDoesNotExist(dismissButton, JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilMainLooperShows { !record.exists() }
        }
    }

    private fun cutOffBackup(): ByteArray {
        val out = ByteArrayOutputStream()
        val manifest = LibraryArchiveManifest(createdAtEpochMillis = CREATED_AT, hikeCount = 2)
        LibraryArchiveWriter(out).writeManifest(manifest)
        return out.toByteArray()
    }

    private fun launchIntent(): Intent = Intent(context, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
    }

    private companion object {
        const val CREATED_AT = 1_780_000_000_000L
        val dismissButton = hasTestTag(LibraryStorageTestTags.INTERRUPTED_TRANSFER_DISMISS)
    }
}
