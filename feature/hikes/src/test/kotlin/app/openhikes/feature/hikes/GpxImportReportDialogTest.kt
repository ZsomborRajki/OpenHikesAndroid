package app.openhikes.feature.hikes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.LeftOutPhotos
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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

    @Test
    fun namesThePicturesAndroidCannotOpenAndHowManyThereWere() {
        var report by mutableStateOf(unopened(1, "photo-2.tiff"))
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) { GpxImportReportDialog(report = report, onDismiss = {}) }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_MESSAGE).assertTextEquals(
            "1 photo (photo-2.tiff) wasn’t imported, because Android can’t open it."
        )

        report = unopened(5, "photo-1.tiff", "photo-2.tiff", "photo-3.tiff")
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_MESSAGE).assertTextEquals(
            "5 photos (photo-1.tiff, photo-2.tiff, photo-3.tiff…) weren’t imported, because Android can’t open them."
        )
    }

    @Test
    fun givesATooLargePhotoAReasonOfItsOwnBesideOneAndroidCannotOpen() {
        var report by mutableStateOf(tooLarge(1, "photo-7.dng"))
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) { GpxImportReportDialog(report = report, onDismiss = {}) }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_MESSAGE)
            .assertTextEquals("1 photo (photo-7.dng) wasn’t imported, because it’s too large.")

        report = tooLarge(4, "photo-7.dng", "photo-8.dng", "photo-9.dng")
            .copy(unopenedPhotos = LeftOutPhotos(1, listOf("photo-2.tiff")))
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_MESSAGE).assertTextEquals(
            "1 photo (photo-2.tiff) wasn’t imported, because Android can’t open it. " +
                "4 photos (photo-7.dng, photo-8.dng, photo-9.dng…) weren’t imported, because they’re too large."
        )
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp")
    fun longFileNamesAtDoubleFontScrollAndKeepDismissInReach() {
        val names = Array(LeftOutPhotos.MAX_NAMES) { "W".repeat(MAX_SHOWN_FILE_NAME_CHARACTERS) + "…" }
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                OpenHikesTheme(dynamicColor = false) {
                    GpxImportReportDialog(report = unopened(5, *names), onDismiss = {})
                }
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_MESSAGE).assert(hasScrollAction())
        composeRule.onNodeWithTag(OpenHikesTestTags.GPX_IMPORT_REPORT_DISMISS).assertIsDisplayed()
    }

    private fun unopened(count: Int, vararg names: String) = GpxImportReport(
        importedCount = 1,
        offeredTrackCount = 1,
        unopenedPhotos = LeftOutPhotos(count, names.toList())
    )

    private fun tooLarge(count: Int, vararg names: String) = GpxImportReport(
        importedCount = 1,
        offeredTrackCount = 1,
        tooLargePhotos = LeftOutPhotos(count, names.toList())
    )
}
