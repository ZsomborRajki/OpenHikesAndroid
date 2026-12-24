package app.openhikes.shell

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.LibraryRecoveryState
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.feature.recording.R as RecordingR
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What a launch has to say about the library comes one dialog at a time, the most pressing first. */
@RunWith(RobolectricTestRunner::class)
class LibraryNoticeHostsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val phoneFull = MutableStateFlow<Boolean?>(null)
    private val transfer = MutableStateFlow<LibraryBackupState>(
        LibraryBackupState.Finished(LibraryBackupOutcome.Interrupted(backupFile = null))
    )
    private var isStartLost by mutableStateOf(false)

    @Test
    fun aFullPhoneIsSaidBeforeAnUnfinishedBackupWhichWaitsForItToBeDismissed() {
        show()
        // Not known yet whether the phone is full, so the backup is not told out of turn.
        fullPhone().assertDoesNotExist()
        unfinishedTransfer().assertDoesNotExist()

        phoneFull.value = true
        fullPhone().assertIsDisplayed()
        unfinishedTransfer().assertDoesNotExist()

        composeRule.onNodeWithTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS).performClick()
        fullPhone().assertDoesNotExist()
        unfinishedTransfer().assertIsDisplayed().performClick()
        unfinishedTransfer().assertDoesNotExist()
    }

    @Test
    fun aRecordingThatNeverBeganIsSaidBeforeBoth() {
        isStartLost = true
        phoneFull.value = true
        show()
        fullPhone().assertDoesNotExist()
        unfinishedTransfer().assertDoesNotExist()

        isStartLost = false
        fullPhone().assertIsDisplayed()
        unfinishedTransfer().assertDoesNotExist()
    }

    private fun show() = composeRule.setContent {
        OpenHikesTheme(dynamicColor = false) {
            LibraryNoticeHosts(
                chrome = LibraryNoticeChrome(
                    temporaryLibrary = TemporaryLibraryChrome(
                        showsNotice = MutableStateFlow(false),
                        isPhoneFull = phoneFull,
                        canRecover = MutableStateFlow(false),
                        recovery = MutableStateFlow(LibraryRecoveryState.Idle),
                        onSourcePicked = {},
                        onDismiss = { phoneFull.value = false }
                    ),
                    transfer = transfer,
                    onDismissInterruptedTransfer = { transfer.value = LibraryBackupState.Idle }
                ),
                isStartLost = isStartLost
            )
        }
    }

    private fun fullPhone() = composeRule.onNodeWithText(
        ApplicationProvider.getApplicationContext<Context>()
            .getString(RecordingR.string.recording_failure_storage_full)
    )

    private fun unfinishedTransfer() = composeRule.onNodeWithTag(LibraryStorageTestTags.INTERRUPTED_TRANSFER_DISMISS)
}
