package app.openhikes.feature.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.InterruptedBackupFile
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-port", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InterruptedLibraryTransferHostTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val state = MutableStateFlow<LibraryBackupState>(LibraryBackupState.Idle)

    /** Nobody has looked since: a file can be gone, whole, or still the older one. */
    @Test
    fun saysOfTheFileOfABackupThatDidNotFinishOnlyWhatIsKnown() {
        showHost()
        composeRule.onNodeWithTag(LibraryStorageTestTags.INTERRUPTED_TRANSFER_DISMISS).assertDoesNotExist()

        val sentences = mapOf(
            // Not to delete it: the hiker may have saved the next backup over it.
            InterruptedBackupFile(FILE_NAME) to
                "If “$FILE_NAME” is still there, it may be incomplete. Don’t rely on it. ",
            InterruptedBackupFile(name = null) to "",
            InterruptedBackupFile(FILE_NAME, isUntouchedOlderFile = true) to
                "OpenHikes didn’t change the older file you chose to replace. "
        )
        for ((file, sentence) in sentences) {
            state.value = interrupted(file)
            composeRule.onNodeWithText(text(R.string.settings_backup_interrupted_title)).assertIsDisplayed()
            composeRule.onNodeWithText(
                "Your last library backup didn’t finish because OpenHikes was closed. " + sentence +
                    "Back up again, and keep OpenHikes open until it’s done."
            ).assertIsDisplayed()
        }
    }

    @Test
    fun saysThatARestoreDidNotFinishUntilItsButtonIsTapped() {
        showHost()
        state.value = interrupted(backupFile = null)

        composeRule.onNodeWithText(text(R.string.settings_restore_interrupted_title)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.settings_restore_interrupted)).assertIsDisplayed()
        composeRule.onNodeWithTag(LibraryStorageTestTags.INTERRUPTED_TRANSFER_DISMISS)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.onNodeWithText(text(R.string.settings_restore_interrupted_title)).assertDoesNotExist()
    }

    @Test
    fun leavesABackupThatFailedWhileTheAppRanToSettings() {
        showHost()
        state.value = LibraryBackupState.Finished(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.WRITE_FAILED)
        )

        composeRule.onNodeWithTag(LibraryStorageTestTags.INTERRUPTED_TRANSFER_DISMISS).assertDoesNotExist()
    }

    private fun showHost() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                InterruptedLibraryTransferHost(state, onDismiss = { state.value = LibraryBackupState.Idle })
            }
        }
    }

    private fun interrupted(backupFile: InterruptedBackupFile?) =
        LibraryBackupState.Finished(LibraryBackupOutcome.Interrupted(backupFile))

    private fun text(@StringRes id: Int): String = context.getString(id)

    private companion object {
        const val FILE_NAME = "OpenHikes Library 2026-12-14.zip"
    }
}
