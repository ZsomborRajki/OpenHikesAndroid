package app.openhikes.feature.community

import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.android.FakeHikeLandings
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CommunitySaveFailureHostTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val repository = FakeHikeRepository()
    private val saver = CommunityTrailSaver(
        hikeRepository = repository,
        landings = FakeHikeLandings(),
        applicationScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
    )

    @Test
    fun namesEachTrailThatCouldNotBeSavedUntilItsDialogIsDismissed() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) { CommunitySaveFailureHost(saver) }
        }
        composeRule.onNode(isDialog()).assertDoesNotExist()

        failToSave(CommunityTestFixtures.almbachklammTrail().toListing())
        failToSave(CommunityTestFixtures.gruensteinTrail().toListing())

        // One dialog at a time, so TalkBack moves to it and reads it whichever screen is up.
        composeRule.onNode(isDialog()).assertExists()
        composeRule.onNodeWithText("Almbachklamm Trail").assertExists()
        composeRule.onNodeWithText("Couldn’t save this hike to your library.").assertExists()

        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_SAVE_FAILURE_DISMISS).performClick()
        composeRule.onNodeWithText("Almbachklamm Trail").assertDoesNotExist()
        composeRule.onNodeWithText("Grünstein Ridge").assertExists()

        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_SAVE_FAILURE_DISMISS).performClick()
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    private fun failToSave(listing: CommunityListing) {
        repository.nextCommunityImportFailure = IOException("disk full")
        val save = saver.save(listing.id, listing.title, photoSearch = null) {
            CommunityTrailToSave(listing = listing, route = listing.route, photos = emptyList())
        }
        saver.sayElsewhere(checkNotNull(save))
        composeRule.waitForIdle()
    }
}
