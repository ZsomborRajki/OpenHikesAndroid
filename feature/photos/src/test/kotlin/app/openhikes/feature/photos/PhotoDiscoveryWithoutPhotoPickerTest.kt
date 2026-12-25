package app.openhikes.feature.photos

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import app.openhikes.core.data.PickedPhotoMatchReader
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakePhotoFileIo
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** *Photos of This Hike* on a phone where Android does not let OpenHikes open the photo picker. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class PhotoDiscoveryWithoutPhotoPickerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var timesAsked = 0

    private val refusingPhone = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                timesAsked++
                throw SecurityException("Permission Denial: starting Intent")
            }
        }
    }

    @Test
    fun aRefusedPickerIsSaidAndCanBeTriedAgain() {
        show()

        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_PICK_BUTTON).performClick()
        composeRule.onNodeWithText(PICKER_FAILED).assertIsDisplayed()

        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_PICK_BUTTON).performClick()
        composeRule.waitForIdle()
        assertThat(timesAsked).isEqualTo(2)
    }

    private fun show() {
        val dispatcher = UnconfinedTestDispatcher()
        val hike = Hike(
            id = HikeId("hike"),
            title = "Timed Hike",
            dateEpochMillis = START,
            distanceMeters = 1_000.0,
            route = listOf(
                RouteCoordinate(47.70, 12.80, timestampEpochMillis = START),
                RouteCoordinate(47.71, 12.81, timestampEpochMillis = START + 60_000L)
            )
        )
        val viewModel = PhotoDiscoveryViewModel(
            rawHikeId = hike.id.value,
            hikeRepository = FakeHikeRepository(listOf(hike)),
            reader = PickedPhotoMatchReader(FakePhotoFileIo(), dispatcher),
            defaultDispatcher = dispatcher
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides refusingPhone) {
                OpenHikesTheme(dynamicColor = false) {
                    PhotoDiscoveryRoute(hikeId = hike.id, onDone = {}, viewModel = viewModel)
                }
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val START = 1_770_000_000_000L
        const val PICKER_FAILED = "Some photos couldn’t be opened. Try choosing them again."
    }
}
