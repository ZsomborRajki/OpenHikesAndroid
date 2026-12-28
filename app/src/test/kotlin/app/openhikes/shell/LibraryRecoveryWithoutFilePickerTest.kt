package app.openhikes.shell

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryRecoveryState
import app.openhikes.core.testing.android.LiveRegionReadings
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Recovering a damaged library on a phone where no app opens Android’s file picker. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-port")
class LibraryRecoveryWithoutFilePickerTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val phone = shadowOf(ApplicationProvider.getApplicationContext<Application>())
    private val showsNotice = MutableStateFlow(true)
    private val recovery = MutableStateFlow<LibraryRecoveryState>(LibraryRecoveryState.Idle)
    private val picked = mutableListOf<String?>()

    @Test
    fun eachTapSaysThatNothingWasRestoredAndTheNoticeCanStillBeDismissed() {
        phone.checkActivities(true)
        val readings = LiveRegionReadings(composeRule)
        show()
        assertThat(readings.next()).isEmpty()

        tapRestore()
        composeRule.onNodeWithText(NO_PICKER).assertIsDisplayed()
        assertThat(readings.next()).containsExactly(NO_PICKER)

        tapRestore()
        assertThat(readings.next()).containsExactly(NO_PICKER)
        assertThat(picked).isEmpty()

        composeRule.onNodeWithTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS).performClick()
        assertThat(showsNotice.value).isFalse()
        composeRule.onNodeWithText(NO_PICKER).assertDoesNotExist()
    }

    @Test
    fun onceThePickerIsBackTheBackupIsPickedAndItsOwnFailureIsSaid() {
        phone.checkActivities(true)
        show()
        tapRestore()

        phone.checkActivities(false)
        composeRule.waitForIdle()
        // The tap that failed is over: nothing of it is asked for later.
        assertThat(shadowOf(composeRule.activity).nextStartedActivityForResult).isNull()

        tapRestore()
        answerPicker()
        assertThat(picked).containsExactly(BACKUP)
        composeRule.onNodeWithText(NO_PICKER).assertDoesNotExist()

        recovery.value = LibraryRecoveryState.Failed(LibraryBackupFailure.NOT_A_BACKUP)
        composeRule.onNodeWithText("This file isn’t an OpenHikes library backup.").assertIsDisplayed()
    }

    @Test
    fun restoreLimitsAreAnnouncedWhenThePickerReturnsAnOversizedBackup() {
        assertRestoreFailure(
            LibraryBackupFailure.TOO_LARGE,
            "This backup exceeds OpenHikes’ restore limits. " +
                "Keep the original file and try a smaller, compatible backup."
        )
    }

    @Test
    fun aFullPhoneCanRetryTheSameBackupAfterFreeingSpace() {
        assertRestoreFailure(
            LibraryBackupFailure.INSUFFICIENT_SPACE,
            "There isn’t enough room to restore this backup. Free up some space, then try again."
        )
    }

    private fun assertRestoreFailure(reason: LibraryBackupFailure, message: String) {
        val readings = LiveRegionReadings(composeRule)
        phone.checkActivities(false)
        show()
        tapRestore()
        answerPicker()

        recovery.value = LibraryRecoveryState.Failed(reason)
        composeRule.onNodeWithText(message).assertIsDisplayed()
        assertThat(readings.next()).containsExactly(message)
    }

    /** New words in the message of the last backup would be read once for them and once for the try. */
    @Test
    fun aPickerThatDoesNotOpenAfterAFailedRestoreIsReadOnce() {
        val readings = LiveRegionReadings(composeRule)
        recovery.value = LibraryRecoveryState.Failed(LibraryBackupFailure.NOT_A_BACKUP)
        show()
        readings.next()

        phone.checkActivities(true)
        tapRestore()
        assertThat(readings.next()).containsExactly(NO_PICKER)
    }

    private fun tapRestore() {
        composeRule.onNodeWithTag(LibraryStorageTestTags.PICK_RECOVERY_BACKUP).performClick()
        composeRule.waitForIdle()
    }

    private fun answerPicker() {
        val activity = shadowOf(composeRule.activity)
        val asked = checkNotNull(activity.nextStartedActivityForResult).intent
        assertThat(asked.action).isEqualTo(Intent.ACTION_OPEN_DOCUMENT)
        composeRule.runOnUiThread {
            activity.receiveResult(asked, Activity.RESULT_OK, Intent().setData(Uri.parse(BACKUP)))
        }
        composeRule.waitForIdle()
    }

    private fun show() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TemporaryLibraryNoticeHost(
                    TemporaryLibraryChrome(
                        showsNotice = showsNotice,
                        isPhoneFull = MutableStateFlow(false),
                        canRecover = MutableStateFlow(true),
                        recovery = recovery,
                        onSourcePicked = { picked += it },
                        onDismiss = { showsNotice.value = false }
                    )
                )
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val BACKUP = "content://files/library.zip"
        const val NO_PICKER = "Couldn’t open the file picker. It may be turned off on this phone. Nothing was restored."
    }
}
