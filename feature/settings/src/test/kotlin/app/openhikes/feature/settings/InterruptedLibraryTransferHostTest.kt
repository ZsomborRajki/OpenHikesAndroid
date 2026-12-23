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
import app.openhikes.core.model.InterruptedBackupFile.Fate
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-port", fontScale = 2.0f)
class InterruptedLibraryTransferHostTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val state = MutableStateFlow<LibraryBackupState>(LibraryBackupState.Idle)

    @Test
    fun saysWhatBecameOfTheFileOfABackupThatDidNotFinish() {
        showHost()
        composeRule.onNodeWithTag(LibraryStorageTestTags.INTERRUPTED_TRANSFER_DISMISS).assertDoesNotExist()

        val sentences = mapOf(
            Fate.REMOVED to text(R.string.settings_backup_interrupted_removed),
            Fate.OLDER_FILE_KEPT to text(R.string.settings_backup_interrupted_older_kept),
            Fate.MAY_BE_INCOMPLETE to text(R.string.settings_backup_may_be_incomplete, FILE_NAME)
        )
        assertThat(sentences.keys).containsExactlyElementsIn(Fate.entries)
        for ((fate, sentence) in sentences) {
            state.value = interrupted(InterruptedBackupFile(FILE_NAME, fate))
            composeRule.onNodeWithText(text(R.string.settings_backup_interrupted_title)).assertIsDisplayed()
            composeRule.onNodeWithText(sentence, substring = true).assertIsDisplayed()
        }
        // Nobody may have been able to look: the file can be gone, whole, or still the older one.
        assertThat(sentences.getValue(Fate.MAY_BE_INCOMPLETE)).startsWith("If “$FILE_NAME” is still there, it may be")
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

    private fun text(@StringRes id: Int, vararg arguments: Any): String = context.getString(id, *arguments)

    private companion object {
        const val FILE_NAME = "OpenHikes Library 2026-12-14.zip"
    }
}
