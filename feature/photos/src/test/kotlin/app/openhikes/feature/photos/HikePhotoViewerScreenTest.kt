package app.openhikes.feature.photos

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.PhotoUnavailableReason
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeCommonsPhotoRefetchRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HikePhotoViewerScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun repositoryUpdateDuringConfirmationDeletesConfirmedPhotoWithoutSwitchingToInsertedPage() {
        val hikeId = HikeId("h1")
        val p0 = HikePhoto(id = "p0", hikeId = hikeId, capturedAtEpochMillis = 500L)
        val p1 = HikePhoto(id = "p1", hikeId = hikeId, capturedAtEpochMillis = 1_000L)
        val p2 = HikePhoto(id = "p2", hikeId = hikeId, capturedAtEpochMillis = 2_000L)
        val repo = ScreenTestHikeRepository(sampleHike(hikeId, listOf(p1, p2)))
        val viewModel = createViewModel(hikeId, "p1", repo)

        setViewerContent(viewModel)
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_VIEWER))
        composeRule.onNodeWithText("1 of 2").assertIsDisplayed()

        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DELETE_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_DELETE_DIALOG))

        // Insert p0 before p1 while dialog is open; pager scrolls to index 1 without switching away from p1.
        repo.updateHike(sampleHike(hikeId, listOf(p0, p1, p2)))
        composeRule.waitUntil { viewModel.uiState.value.photos.size == 3 }
        composeRule.onNodeWithText("2 of 3").assertIsDisplayed()

        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DELETE_CONFIRM).performClick()
        composeRule.waitUntil { repo.removedPhotoCalls.isNotEmpty() }

        assertThat(repo.removedPhotoCalls).containsExactly(hikeId to "p1")
        composeRule.waitUntil { viewModel.uiState.value.photos.map { it.id } == listOf("p0", "p2") }
        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p2")
        composeRule.onNodeWithText("2 of 2").assertIsDisplayed()
    }

    @Test
    fun failedDeletePreservesSelectedImageInUiAndAllowsRetryFromUnavailablePage() {
        val hikeId = HikeId("h1")
        val p1 = HikePhoto(id = "p1", hikeId = hikeId, capturedAtEpochMillis = 1_000L)
        val p2 = HikePhoto(id = "p2", hikeId = hikeId, capturedAtEpochMillis = 2_000L)
        val repo = ScreenTestHikeRepository(sampleHike(hikeId, listOf(p1, p2))).apply {
            delegate.putPhotoBytesForTest("p1", ByteArray(0))
            delegate.nextPhotoRemoveFailure = IOException("Storage busy")
        }
        val viewModel = createViewModel(hikeId, "p1", repo)

        setViewerContent(viewModel)
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_REMOVE_BUTTON))
        composeRule.onNodeWithText("1 of 2").assertIsDisplayed()

        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_REMOVE_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_DELETE_DIALOG))
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DELETE_CONFIRM).performClick()

        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_UNAVAILABLE))
        composeRule.onNodeWithText("Couldn’t delete this photo right now.").assertIsDisplayed()
        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p1")
        composeRule.onNodeWithText("1 of 2").assertIsDisplayed()

        composeRule.onNodeWithText("Close").performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_REMOVE_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_DELETE_DIALOG))
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DELETE_CONFIRM).performClick()

        composeRule.waitUntil { viewModel.uiState.value.photos.map { it.id } == listOf("p2") }
        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p2")
        composeRule.onNodeWithText("1 of 1").assertIsDisplayed()
    }

    @Test
    fun aPhotoLandingOrLeavingDuringASwipeLeavesDeleteOnThePhotoShown() {
        val hikeId = HikeId("h1")
        val photos = (0..3).map { HikePhoto(id = "p$it", hikeId = hikeId, capturedAtEpochMillis = 1_000L * (it + 1)) }
        val repo = ScreenTestHikeRepository(sampleHike(hikeId, photos.drop(1)))
        val viewModel = createViewModel(hikeId, "p2", repo)
        setViewerContent(viewModel)
        composeRule.onNodeWithText("2 of 3").assertIsDisplayed()

        composeRule.onRoot().performTouchInput {
            down(center)
            repeat(3) { moveBy(Offset(-width / 10f, 0f)) }
        }
        repo.updateHike(sampleHike(hikeId, photos))
        composeRule.onNodeWithText("3 of 4").assertIsDisplayed()

        // The open photo goes, and with it the one the viewer would have moved on to.
        repo.updateHike(sampleHike(hikeId, photos.take(2)))
        composeRule.onNodeWithText("2 of 2").assertIsDisplayed()
        composeRule.onRoot().performTouchInput { up() }
        composeRule.onRoot().performTouchInput { swipeRight() }
        composeRule.onNodeWithText("1 of 2").assertIsDisplayed()

        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DELETE_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DELETE_CONFIRM).performClick()
        composeRule.waitForIdle()
        assertThat(repo.removedPhotoCalls).containsExactly(hikeId to "p0")
        composeRule.onNodeWithText("1 of 1").assertIsDisplayed()
    }

    @Test
    fun theCreditBarLinksACommonsCopyToItsPageAndLicenseAndDatesTheHikersOwn() {
        val hikeId = HikeId("h1")
        val own = HikePhoto(id = "own", hikeId = hikeId, capturedAtEpochMillis = 1_000L)
        val commons = HikePhoto(
            id = "commons",
            hikeId = hikeId,
            capturedAtEpochMillis = 2_000L,
            importedAuthorName = "Clara Berg",
            license = HikePhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Thumsee.jpg"
            )
        )
        var uiState by mutableStateOf(
            HikePhotoViewerUiState(hikeTitle = "Thumsee Loop", photos = listOf(own, commons), currentPhotoId = "own")
        )
        val opened = mutableListOf<String>()
        composeRule.setContent {
            OpenHikesTheme(darkTheme = true, dynamicColor = false) {
                HikePhotoViewerScreen(
                    uiState = uiState,
                    loadPageContent = { PhotoPageContent.Unavailable(PhotoUnavailableReason.NOT_ON_THIS_DEVICE) },
                    onAction = {},
                    onBack = {},
                    onOpenUrl = { opened += it },
                    zoneId = ZoneId.of("UTC")
                )
            }
        }

        // The hiker's own photo goes by when it was taken, under the hike's title, and links nowhere.
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_CREDIT)
            .assert(hasText("Thumsee Loop", substring = true))
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_LICENSE_CREDIT).assertDoesNotExist()

        uiState = uiState.copy(currentPhotoId = "commons")
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_CREDIT)
            .assert(hasText("From Wikimedia Commons", substring = true))
            .assert(hasText("Photo by Clara Berg", substring = true))
            .performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_LICENSE_CREDIT).performClick()
        assertThat(opened).containsExactly(
            "https://commons.wikimedia.org/wiki/File:Thumsee.jpg",
            "https://creativecommons.org/licenses/by-sa/4.0/"
        ).inOrder()
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land", fontScale = 2f)
    fun anUnreadablePhotosNoticeStandsClearOfBothBarsInLandscapeAtLargeText() {
        val hikeId = HikeId("h1")
        val commons = HikePhoto(
            id = "commons",
            hikeId = hikeId,
            capturedAtEpochMillis = 2_000L,
            importedAuthorName = "Clara Berg",
            license = HikePhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Thumsee.jpg"
            )
        )
        composeRule.setContent {
            OpenHikesTheme(darkTheme = true, dynamicColor = false) {
                HikePhotoViewerScreen(
                    uiState = HikePhotoViewerUiState(
                        hikeTitle = "Thumsee Loop",
                        photos = listOf(commons),
                        currentPhotoId = "commons"
                    ),
                    loadPageContent = { PhotoPageContent.Unavailable(PhotoUnavailableReason.UNREADABLE) },
                    onAction = {},
                    onBack = {},
                    onOpenUrl = {}
                )
            }
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_REMOVE_BUTTON))
        val topBarBottom = composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).getBoundsInRoot().bottom
        val creditTop = minOf(
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_CREDIT).getBoundsInRoot().top,
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_LICENSE_CREDIT).getBoundsInRoot().top
        )

        // Too tall for the room between the bars, the notice scrolls there, from its title to its
        // last button.
        val title = composeRule.onNodeWithText("Photo Unavailable").performScrollTo()
        assertThat(title.getBoundsInRoot().top).isAtLeast(topBarBottom)
        val remove = composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_REMOVE_BUTTON).performScrollTo()
        assertThat(remove.getBoundsInRoot().bottom).isAtMost(creditTop)
    }

    private fun setViewerContent(viewModel: HikePhotoViewerViewModel) {
        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            OpenHikesTheme(darkTheme = true, dynamicColor = false) {
                HikePhotoViewerScreen(
                    uiState = uiState,
                    loadPageContent = viewModel::loadPageContent,
                    onAction = viewModel::onAction,
                    onBack = {},
                    onOpenUrl = {}
                )
            }
        }
    }

    private fun createViewModel(hikeId: HikeId, startPhotoId: String, repo: HikeRepository): HikePhotoViewerViewModel =
        HikePhotoViewerViewModel(
            rawHikeId = hikeId.value,
            photoPinWords = EnglishPhotoPinWords,
            startPhotoId = startPhotoId,
            hikeRepository = repo,
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            commonsPhotoRefetch = FakeCommonsPhotoRefetchRepository(),
            defaultDispatcher = UnconfinedTestDispatcher()
        )

    private fun sampleHike(hikeId: HikeId, photos: List<HikePhoto>): Hike = Hike(
        id = hikeId,
        title = "Thumsee Loop",
        distanceMeters = 1_200.0,
        dateEpochMillis = 1_000L,
        route = listOf(
            RouteCoordinate(47.7184, 12.8317, timestampEpochMillis = 1_000L),
            RouteCoordinate(47.7210, 12.8330, timestampEpochMillis = 5_000L)
        ),
        photos = photos
    )

    private class ScreenTestHikeRepository(
        initialHike: Hike,
        val delegate: FakeHikeRepository = FakeHikeRepository(listOf(initialHike))
    ) : HikeRepository by delegate {
        private val hikeStream = MutableStateFlow<Hike?>(initialHike)
        val removedPhotoCalls = mutableListOf<Pair<HikeId, String>>()

        override fun observeHike(hikeId: HikeId): Flow<Hike?> =
            hikeStream.map { hike -> hike?.takeIf { it.id == hikeId } }

        fun updateHike(hike: Hike?) {
            hikeStream.value = hike
        }

        override suspend fun removePhoto(hikeId: HikeId, photoId: String): Result<Unit> {
            removedPhotoCalls += hikeId to photoId
            val result = delegate.removePhoto(hikeId, photoId)
            if (result.isSuccess) {
                hikeStream.value = hikeStream.value?.let { current ->
                    if (current.id == hikeId) {
                        current.copy(photos = current.photos.filterNot { it.id == photoId })
                    } else {
                        current
                    }
                }
            }
            return result
        }
    }
}
