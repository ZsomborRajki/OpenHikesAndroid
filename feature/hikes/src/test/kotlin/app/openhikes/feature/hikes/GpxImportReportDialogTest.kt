package app.openhikes.feature.hikes

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GpxImportReportDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun saysEverythingAFileLeftOutInOneMessageUntilDismissed() {
        var dismissals = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                GpxImportReportDialog(
                    report = GpxImportReport(
                        importedCount = 1,
                        offeredTrackCount = 1,
                        placesPastLimit = 1,
                        photoMarkersPastLimit = 3,
                        photosLeftOut = 2
                    ),
                    onDismiss = { dismissals += 1 }
                )
            }
        }

        // A dialog, so TalkBack moves to it and reads it whichever screen is up.
        composeRule.onNode(isDialog()).assertExists()
        composeRule.onNodeWithText("Not Everything Was Imported").assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_MESSAGE).assertTextEquals(
            "1 more place wasn’t imported, because one file can bring only so many. " +
                "3 more places where photos were taken weren’t imported, because one file can bring only so many. " +
                "2 photos by someone else weren’t imported, because their authors and licenses couldn’t be read."
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_DISMISS).performClick()
        assertThat(dismissals).isEqualTo(1)
    }

    @Test
    fun saysAPhotoMarkerPastItsCapAsAPhotoLocationNeverAsAPlace() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                GpxImportReportDialog(
                    report = GpxImportReport(importedCount = 1, offeredTrackCount = 1, photoMarkersPastLimit = 1),
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_MESSAGE).assertTextEquals(
            "1 more place where a photo was taken wasn’t imported, because one file can bring only so many."
        )
    }
}
