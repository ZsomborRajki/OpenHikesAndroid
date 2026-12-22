package app.openhikes.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The menu shows little of the settings state, so a change runs only the row that shows it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class SettingsMenuRunsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var uiState by mutableStateOf(SettingsUiState(libraryBackup = backingUp(completedHikes = 1)))
    private var watch: ComposableRunWatch? = null

    @After
    fun tearDown() {
        watch?.close()
    }

    @Test
    fun aBackupGettingFurtherRunsItsOwnRowAlone() {
        showMenu()

        val runs = rowRunsWhile { uiState = uiState.copy(libraryBackup = backingUp(completedHikes = 2)) }

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACKUP).assert(hasText("Backing up 2 of 5 hikes…"))
        assertThat(runs).hasSize(1)
    }

    @Test
    fun aChangeTheMenuDoesNotShowRunsNoRow() {
        showMenu()

        val runs = rowRunsWhile { uiState = uiState.copy(photoStorageBytes = 5_000_000L) }

        assertThat(runs).isEmpty()
    }

    /** The rows' own bodies that run because of [change]. */
    private fun rowRunsWhile(change: () -> Unit): List<String> {
        val opened = ComposableRunWatch.open(PACKAGE).also { watch = it }
        composeRule.runOnIdle(change)
        composeRule.waitForIdle()
        opened.close()
        // The menu itself did run, so rows that did not are rows it left alone.
        assertThat(opened.runs.filter { it.startsWith(MENU) }).isNotEmpty()
        return opened.runs.filter { it.startsWith(ROW) }
    }

    private fun showMenu() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsScreen(uiState = uiState, onClose = {}, onOpenCategory = {}, onOpenOfflineMaps = {})
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val PACKAGE = "app.openhikes.feature.settings."
        const val MENU = "app.openhikes.feature.settings.SettingsScreen ("
        const val ROW = "app.openhikes.feature.settings.MenuRow ("

        fun backingUp(completedHikes: Int) =
            LibraryBackupState.Running(LibraryBackupOperation.BACK_UP, completedHikes, totalHikes = 5)
    }
}
