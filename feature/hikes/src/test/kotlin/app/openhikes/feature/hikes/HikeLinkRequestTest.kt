package app.openhikes.feature.hikes

import app.openhikes.core.data.HikeLinkFailure
import app.openhikes.core.data.HikeLinkShare
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.android.FakeHikeLinkRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HikeLinkRequestTest {
    private val links = FakeHikeLinkRepository()

    private fun TestScope.request(): HikeLinkRequest {
        val request = HikeLinkRequest(HIKE_ID, links, backgroundScope)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { request.state.collect {} }
        return request
    }

    private fun TestScope.settled(request: HikeLinkRequest): HikeLinkState {
        testScheduler.runCurrent()
        return request.state.value
    }

    @Test
    fun aLinkIsMadeOnceHoweverOftenItIsAskedFor() = runTest {
        val gate = CompletableDeferred<Unit>()
        links.gate = gate
        val request = request()

        request.share { "" }
        request.share { "" }
        request.askToStop()
        assertThat(settled(request).stage).isEqualTo(HikeLinkStage.Creating)

        gate.complete(Unit)
        val made = settled(request)
        assertThat(links.shareRequests).containsExactly(HIKE_ID)
        assertThat(made.hasLink).isTrue()
        assertThat(made.stage).isEqualTo(
            HikeLinkStage.Ready("https://openhikes.app/${FakeHikeLinkRepository.LINK_ID}", "Thumsee Loop")
        )

        request.onShareSheetOpened(opened = true)
        assertThat(settled(request).stage).isEqualTo(HikeLinkStage.Idle)
    }

    @Test
    fun aShareSheetThatCannotOpenSaysSoAndKeepsTheLink() = runTest {
        val request = request()
        request.share { "" }
        settled(request)

        request.onShareSheetOpened(opened = false)

        val after = settled(request)
        assertThat(after.stage).isEqualTo(HikeLinkStage.ShareFailed(HikeLinkFailure.UNAVAILABLE))
        assertThat(after.hasLink).isTrue()
    }

    @Test
    fun aFailureStaysUntilItIsDismissed() = runTest {
        links.nextShare = HikeLinkShare.Failed(HikeLinkFailure.BUSY)
        val request = request()

        request.share { "" }
        assertThat(settled(request).stage).isEqualTo(HikeLinkStage.ShareFailed(HikeLinkFailure.BUSY))
        request.dismiss()
        assertThat(settled(request).stage).isEqualTo(HikeLinkStage.Idle)
    }

    @Test
    fun aLinkIsStoppedOnlyOnceTheHikerSaysSo() = runTest {
        links.setHasLinks(HIKE_ID, true)
        val request = request()

        request.stop()
        request.askToStop()
        request.dismiss()
        request.stop()
        settled(request)
        assertThat(links.stopRequests).isEmpty()

        request.askToStop()
        request.stop()
        val stopped = settled(request)
        assertThat(links.stopRequests).containsExactly(HIKE_ID)
        assertThat(stopped.hasLink).isFalse()
        assertThat(stopped.stage).isEqualTo(HikeLinkStage.Idle)
    }

    @Test
    fun aStopThatIsNotDoneYetSaysSoAndCanBeAskedAgain() = runTest {
        links.setHasLinks(HIKE_ID, true)
        links.nextStop = HikeLinkFailure.OFFLINE
        val request = request()

        request.askToStop()
        request.stop()

        val after = settled(request)
        assertThat(after.stage).isEqualTo(HikeLinkStage.StopFailed)
        assertThat(after.hasLink).isTrue()
    }

    private companion object {
        val HIKE_ID = HikeId("h1")
    }
}
