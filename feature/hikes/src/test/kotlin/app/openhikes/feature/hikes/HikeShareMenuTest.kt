package app.openhikes.feature.hikes

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.photos.HikeArchivePhotoAvailability
import app.openhikes.core.data.HikeLinkFailure
import app.openhikes.core.data.HikeLinkShare
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.android.FakeHikeLinkRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class HikeShareMenuTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val actions = mutableListOf<HikeShareAction>()
    private val linkJob = SupervisorJob()

    @After
    fun tearDown() {
        linkJob.cancel()
    }

    @Test
    fun aHikeWithoutPhotosOffersItsGpxToShareOrSave() {
        setMenu(hasPhotos = false)

        openMenu()
        composeRule.onNodeWithText("Share GPX File").assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_ARCHIVE_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SAVE_ARCHIVE_BUTTON).assertDoesNotExist()
        // Never walked, it has no walk to put on a picture.
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_PICTURE_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_GPX_BUTTON).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_SHARE_GPX_BUTTON))

        openMenu()
        composeRule.onNodeWithText("Save GPX to Files").performClick()

        assertThat(actions).containsExactly(
            HikeShareAction.Share(HikeExportFormat.GPX),
            HikeShareAction.SaveToFiles(HikeExportFormat.GPX)
        ).inOrder()
    }

    @Test
    fun aHikeWithPhotosAlsoOffersTheArchiveToShareOrSave() {
        setMenu(hasPhotos = true)

        openMenu()
        composeRule.onNodeWithText("Share Hike with Photos").performClick()
        openMenu()
        composeRule.onNodeWithText("Save Hike with Photos to Files").performClick()

        assertThat(actions).containsExactly(
            HikeShareAction.Share(HikeExportFormat.PHOTO_ARCHIVE),
            HikeShareAction.SaveToFiles(HikeExportFormat.PHOTO_ARCHIVE)
        ).inOrder()
    }

    @Test
    fun aWalkedHikeOffersAPictureOfItsWalk() {
        var pictureOpened = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeShareMenuButton(
                    hasPhotos = false,
                    isPreparing = false,
                    onShareAction = { actions += it },
                    canSharePicture = true,
                    onSharePicture = { pictureOpened++ }
                )
            }
        }

        openMenu()
        composeRule.onNodeWithText("Share Picture").assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_PICTURE_BUTTON).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_SHARE_PICTURE_BUTTON))

        assertThat(pictureOpened).isEqualTo(1)
        assertThat(actions).isEmpty()
    }

    @Test
    fun theButtonWaitsWhileAFileIsWritten() {
        var isPreparing by mutableStateOf(true)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeShareMenuButton(hasPhotos = true, isPreparing = isPreparing, onShareAction = { actions += it })
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_MENU_BUTTON)
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Preparing to share"))

        isPreparing = false
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_MENU_BUTTON)
            .assertIsEnabled()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        assertThat(actions).isEmpty()
    }

    @Test
    fun aHikeWithALineOffersALinkAndSaysWhoCanOpenItAndWhereItIsStopped() {
        val links = FakeHikeLinkRepository()
        val request = setLinkMenu(links)

        openMenu()
        composeRule.onNodeWithText(
            "Anyone with the link can see this hike. You can only stop sharing it from this device.",
            useUnmergedTree = true
        ).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_STOP_LINK_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_LINK_BUTTON).performClick()
        composeRule.waitForIdle()

        assertThat(links.shareRequests).containsExactly(HIKE_ID)
        assertThat(request.state.value.stage).isEqualTo(HikeLinkStage.Idle)
        val chooser =
            checkNotNull(shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity)
        val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertThat(send.getStringExtra(Intent.EXTRA_TEXT))
            .isEqualTo("https://openhikes.app/${FakeHikeLinkRepository.LINK_ID}")
        assertThat(send.getStringExtra(Intent.EXTRA_TITLE)).isEqualTo("Thumsee Loop")
        assertThat(actions).isEmpty()
    }

    @Test
    fun aSharedHikeAsksBeforeItsLinkIsStopped() {
        val links = FakeHikeLinkRepository().apply { setHasLinks(HIKE_ID, true) }
        setLinkMenu(links)

        openMenu()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_STOP_LINK_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LINK_STOP_DIALOG).assertExists()
        composeRule.onNodeWithText("This applies to every version of this hike shared from this device.").assertExists()
        assertThat(links.stopRequests).isEmpty()

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LINK_STOP_CONFIRM_BUTTON).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_LINK_STOP_DIALOG))
        assertThat(links.stopRequests).containsExactly(HIKE_ID)
    }

    @Test
    fun aLinkThatCouldNotBeMadeSaysWhy() {
        val links = FakeHikeLinkRepository().apply { nextShare = HikeLinkShare.Failed(HikeLinkFailure.OFFLINE) }
        setLinkMenu(links)

        openMenu()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_LINK_BUTTON).performClick()
        composeRule.onNodeWithText("No Connection").assertExists()
        composeRule.onNodeWithText("Check your connection and try again.").assertExists()

        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_LINK_MESSAGE_DIALOG))
        assertThat(shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity).isNull()
    }

    @Test
    fun aHikeWithNoLineOffersNoLink() {
        setLinkMenu(FakeHikeLinkRepository(), canShareLink = false)

        openMenu()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_LINK_BUTTON).assertDoesNotExist()
    }

    private fun setLinkMenu(links: FakeHikeLinkRepository, canShareLink: Boolean = true): HikeLinkRequest {
        val request = HikeLinkRequest(HIKE_ID, links, CoroutineScope(Dispatchers.Main.immediate + linkJob))
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeShareMenuButton(
                    hasPhotos = false,
                    isPreparing = false,
                    onShareAction = { actions += it },
                    canShareLink = canShareLink,
                    link = HikeLinkControl(request.state, request)
                )
            }
        }
        return request
    }

    private fun setMenu(hasPhotos: Boolean) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeShareMenuButton(hasPhotos = hasPhotos, isPreparing = false, onShareAction = { actions += it })
            }
        }
    }

    private fun openMenu() {
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_MENU_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_SHARE_GPX_BUTTON))
    }

    @Test
    fun partialArchivePromptShowsCountsAndConfirmsOrCancelsForSaveAndShare() {
        val promptActions = mutableListOf<HikeArchivePromptAction>()
        var prompt by mutableStateOf(
            HikeArchivePhotosPrompt(
                target = HikeArchiveExportTarget.SAVE_TO_FILES,
                availability = HikeArchivePhotoAvailability(
                    includedPhotoIds = setOf("p-1"),
                    missingPhotoIds = setOf("p-2")
                )
            )
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeArchivePhotosPromptDialog(
                    prompt = prompt,
                    onAction = { promptActions += it }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_DIALOG).assertExists()
        composeRule.onNodeWithText("Some Photos Aren’t Available").assertExists()
        composeRule.onNodeWithText("1 photo isn’t on this device and won’t be included.").assertExists()
        composeRule.onNodeWithText("Save with 1 Photo").assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_CANCEL_BUTTON).performClick()

        prompt = HikeArchivePhotosPrompt(
            target = HikeArchiveExportTarget.SHARE,
            availability = HikeArchivePhotoAvailability(
                includedPhotoIds = setOf("p-1", "p-2"),
                missingPhotoIds = setOf("p-3", "p-4")
            )
        )
        composeRule.onNodeWithText("2 photos aren’t on this device and won’t be included.").assertExists()
        composeRule.onNodeWithText("Share with 2 Photos").assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_CONFIRM_BUTTON).performClick()

        assertThat(promptActions).containsExactly(
            HikeArchivePromptAction.Dismiss,
            HikeArchivePromptAction.Confirm
        ).inOrder()
    }

    @Test
    fun allMissingPhotosPromptOffersStandaloneGpxInsteadOfZip() {
        val promptActions = mutableListOf<HikeArchivePromptAction>()
        var prompt by mutableStateOf(
            HikeArchivePhotosPrompt(
                target = HikeArchiveExportTarget.SAVE_TO_FILES,
                availability = HikeArchivePhotoAvailability(
                    includedPhotoIds = emptySet(),
                    missingPhotoIds = setOf("p-1", "p-2")
                )
            )
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeArchivePhotosPromptDialog(
                    prompt = prompt,
                    onAction = { promptActions += it }
                )
            }
        }

        composeRule.onNodeWithText("No Photos Available").assertExists()
        composeRule.onNodeWithText(
            "None of this hike’s photos are on this device. You can still save the GPX file instead."
        ).assertExists()
        composeRule.onNodeWithText("Save GPX to Files").assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_CONFIRM_BUTTON).performClick()

        prompt = HikeArchivePhotosPrompt(
            target = HikeArchiveExportTarget.SHARE,
            availability = HikeArchivePhotoAvailability(
                includedPhotoIds = emptySet(),
                missingPhotoIds = setOf("p-1")
            )
        )
        composeRule.onNodeWithText(
            "None of this hike’s photos are on this device. You can still share the GPX file instead."
        ).assertExists()
        composeRule.onNodeWithText("Share GPX File").assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_CANCEL_BUTTON).performClick()

        assertThat(promptActions).containsExactly(
            HikeArchivePromptAction.Confirm,
            HikeArchivePromptAction.Dismiss
        ).inOrder()
    }

    private companion object {
        val HIKE_ID = HikeId("h1")
    }
}
