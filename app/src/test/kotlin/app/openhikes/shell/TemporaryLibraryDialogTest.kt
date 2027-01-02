package app.openhikes.shell

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.openhikes.R
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.feature.recording.R as RecordingR
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The notice a launch on temporary storage opens with: it says what happened and what it means,
 * that a hike recorded meanwhile is still kept, readable at 200% text, and goes away with its one
 * button. A phone with no storage left is named as such, there and where the library opened.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-port", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TemporaryLibraryDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun saysTheLibraryIsOnTemporaryStorageAndDismissesWithOk() = verifyNoticeAndDismiss()

    @Test
    @Config(qualifiers = "ja-rJP-w360dp-h800dp-port")
    fun japaneseNoticeAndDismissButtonFitAtTwoHundredPercentFontScale() {
        assertThat(context.getString(R.string.library_storage_temporary_title)).contains("ハイキング")
        verifyNoticeAndDismiss()
    }

    private fun verifyNoticeAndDismiss() {
        var dismissals = 0
        composeRule.setContent {
            OpenHikesTheme {
                TemporaryLibraryDialog(onDismiss = { dismissals += 1 })
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.library_storage_temporary_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.library_storage_temporary_body)).assertIsDisplayed()
        // A hike recorded on this launch is kept, so the notice does not put the hiker off recording.
        composeRule.onNodeWithText(context.getString(R.string.library_storage_temporary_recording)).assertIsDisplayed()
        composeRule.onNodeWithTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.onNodeWithTag(LibraryStorageTestTags.PICK_RECOVERY_BACKUP).assertDoesNotExist()
        assertThat(dismissals).isEqualTo(1)
    }

    @Test
    fun offersToPickABackupWhenRecoveryIsAvailable() {
        var picks = 0
        composeRule.setContent {
            OpenHikesTheme {
                TemporaryLibraryDialog(onDismiss = {}, onPickBackup = { picks += 1 })
            }
        }

        composeRule.onNodeWithTag(LibraryStorageTestTags.PICK_RECOVERY_BACKUP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertThat(picks).isEqualTo(1)
    }

    @Test
    fun aFullPhoneIsNamedBeforeWhatItKeepsTheHikerFrom() {
        composeRule.setContent {
            OpenHikesTheme {
                TemporaryLibraryDialog(onDismiss = {}, isPhoneFull = true)
            }
        }

        val full = composeRule.onNodeWithText(context.getString(RecordingR.string.recording_failure_storage_full))
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val unavailable = composeRule.onNodeWithText(context.getString(R.string.library_storage_temporary_body))
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertThat(full.bottom).isLessThan(unavailable.top)
    }

    @Test
    fun aFullPhoneWhoseLibraryOpenedIsSaidOnItsOwn() {
        var dismissals = 0
        composeRule.setContent {
            OpenHikesTheme {
                FullPhoneDialog(onDismiss = { dismissals += 1 })
            }
        }

        composeRule.onNodeWithText(context.getString(RecordingR.string.recording_failure_storage_full))
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.library_storage_temporary_title)).assertDoesNotExist()
        composeRule.onNodeWithTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertThat(dismissals).isEqualTo(1)
    }

    @Test
    @Config(qualifiers = "de-rDE-w320dp-h240dp-land")
    fun aFullPhoneIsReadToItsEndInAShortWindow() {
        composeRule.setContent {
            OpenHikesTheme {
                FullPhoneDialog(onDismiss = {})
            }
        }

        val area = composeRule.onNode(hasScrollAction()).performTouchInput { repeat(5) { swipeUp() } }
        val text = composeRule.onNodeWithText(context.getString(RecordingR.string.recording_failure_storage_full))

        assertThat(text.getUnclippedBoundsInRoot().bottom).isAtMost(area.getUnclippedBoundsInRoot().bottom)
        composeRule.onNodeWithTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS).assertIsDisplayed()
    }
}
