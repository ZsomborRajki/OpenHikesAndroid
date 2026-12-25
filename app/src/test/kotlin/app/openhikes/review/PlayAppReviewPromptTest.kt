package app.openhikes.review

import android.app.Activity
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.AppReviewMoment
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.android.play.core.review.ReviewException
import com.google.android.play.core.review.ReviewInfo
import com.google.android.play.core.review.ReviewManager
import com.google.android.play.core.review.model.ReviewErrorCode
import com.google.android.play.core.review.testing.FakeReviewManager
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController

/**
 * Google Play's rating card is asked for over the screen in front, and asks nothing, silently and
 * without a crash, under a UI-test launch, with no screen in front, or when Play refuses, fails,
 * or is missing. Play itself is never reached: [StubReviewManager] answers in its place.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PlayAppReviewPromptTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val screenInFront = ScreenInFront()
    private val manager = StubReviewManager(context)

    @Test
    fun aMomentWithTheAppInFrontPutsPlaysCardOverIt() = runTest {
        val screen = openScreen()

        prompt().ask(AppReviewMoment.RECORDING_NAMED)
        idleMainLooper()

        assertThat(manager.requests).isEqualTo(1)
        assertThat(manager.launchedOver).containsExactly(screen.get())
    }

    /** Play's quota is the only pacing: the app keeps no count, so every moment asks. */
    @Test
    fun everyMomentAsksAndPlayDecidesWhetherAnythingShows() = runTest {
        openScreen()
        val prompt = prompt()

        prompt.ask(AppReviewMoment.RECORDING_NAMED)
        prompt.ask(AppReviewMoment.TRAIL_FINISHED)
        idleMainLooper()

        assertThat(manager.requests).isEqualTo(2)
        assertThat(manager.launchedOver).hasSize(2)
    }

    @Test
    fun aMomentWithNoScreenInFrontAsksNothing() = runTest {
        val screen = openScreen()
        screen.pause()

        prompt().ask(AppReviewMoment.TRAIL_FINISHED)
        idleMainLooper()

        assertThat(manager.requests).isEqualTo(0)
        assertThat(manager.launchedOver).isEmpty()
    }

    @Test
    fun aUiTestLaunchNeverReachesPlay() = runTest {
        openScreen()

        prompt(LaunchConfig(isUiTesting = true)).ask(AppReviewMoment.RECORDING_NAMED)
        idleMainLooper()

        assertThat(manager.requests).isEqualTo(0)
    }

    /** A phone without the official Play Store refuses the request before anything is sent. */
    @Test
    fun aRefusedRequestShowsNothing() = runTest {
        openScreen()
        manager.answer = { Tasks.forException(ReviewException(ReviewErrorCode.PLAY_STORE_NOT_FOUND)) }

        prompt().ask(AppReviewMoment.RECORDING_NAMED)
        idleMainLooper()

        assertThat(manager.requests).isEqualTo(1)
        assertThat(manager.launchedOver).isEmpty()
    }

    @Test
    fun aLibraryThatThrowsShowsNothingAndTakesNothingDown() = runTest {
        openScreen()
        manager.answer = { throw IllegalStateException("Play could not be bound") }
        prompt().ask(AppReviewMoment.RECORDING_NAMED)

        manager.answer = { Tasks.forResult(manager.reviewInfo) }
        manager.launchFails = true
        prompt().ask(AppReviewMoment.TRAIL_FINISHED)

        prompt(createReviewManager = { throw IllegalStateException("No Play review service") })
            .ask(AppReviewMoment.TRAIL_FINISHED)
        idleMainLooper()

        assertThat(manager.requests).isEqualTo(2)
        assertThat(manager.launchedOver).isEmpty()
    }

    @Test
    fun aScreenThatLeftBeforePlayAnsweredGetsNoCard() = runTest {
        val screen = openScreen()
        val answer = TaskCompletionSource<ReviewInfo>()
        manager.answer = { answer.task }

        prompt().ask(AppReviewMoment.TRAIL_FINISHED)
        idleMainLooper()
        screen.pause()
        answer.setResult(manager.reviewInfo)
        idleMainLooper()

        assertThat(manager.requests).isEqualTo(1)
        assertThat(manager.launchedOver).isEmpty()
    }

    @Test
    fun anAutomaticFinishAsksNothingWhileAFormOrQuestionIsOpen() = runTest {
        var editing = true
        val screen = openScreen { editing }
        val prompt = prompt()
        prompt.ask(AppReviewMoment.TRAIL_FINISHED)
        editing = false
        screen.windowFocusChanged(false)
        prompt.ask(AppReviewMoment.TRAIL_FINISHED)
        idleMainLooper()

        assertThat(manager.requests).isEqualTo(0)
        screen.windowFocusChanged(true)
        idleMainLooper()
        assertThat(manager.launchedOver).isEmpty()
        prompt.ask(AppReviewMoment.TRAIL_FINISHED)
        idleMainLooper()
        assertThat(manager.launchedOver).containsExactly(screen.get())
    }

    @Test
    fun aDeleteQuestionTakesFocusBeforePlayAnswersTheSave() = runTest {
        val screen = openScreen()
        val answer = TaskCompletionSource<ReviewInfo>()
        manager.answer = { answer.task }
        prompt().ask(AppReviewMoment.RECORDING_NAMED)
        screen.windowFocusChanged(false)
        answer.setResult(manager.reviewInfo)
        idleMainLooper()

        assertThat(manager.requests).isEqualTo(1)
        assertThat(manager.launchedOver).isEmpty()
    }

    @Test
    fun aFormCanOpenWhilePlayIsAnswering() = runTest {
        var editing = false
        openScreen { editing }
        val answer = TaskCompletionSource<ReviewInfo>()
        manager.answer = { answer.task }
        prompt().ask(AppReviewMoment.TRAIL_FINISHED)
        editing = true
        answer.setResult(manager.reviewInfo)
        idleMainLooper()

        assertThat(manager.requests).isEqualTo(1)
        assertThat(manager.launchedOver).isEmpty()
    }

    private fun openScreen(isFormOpen: () -> Boolean = { false }): ActivityController<ComponentActivity> =
        Robolectric.buildActivity(ComponentActivity::class.java).create().also { controller ->
            screenInFront.follow(controller.get(), isFormOpen)
            controller.start().resume().visible().windowFocusChanged(true)
        }

    private fun TestScope.prompt(
        launchConfig: LaunchConfig = LaunchConfig.Production,
        createReviewManager: () -> ReviewManager = { manager }
    ) = PlayAppReviewPrompt(
        screenInFront = screenInFront,
        launchConfigHolder = LaunchConfigHolder(launchConfig),
        applicationScope = backgroundScope,
        mainDispatcher = UnconfinedTestDispatcher(testScheduler),
        createReviewManager = createReviewManager
    )

    private fun idleMainLooper() = shadowOf(Looper.getMainLooper()).idle()

    /** Answers in Play's place, with the review library's own fake for the card it would show. */
    private class StubReviewManager(context: Context) : ReviewManager {
        val reviewInfo: ReviewInfo = FakeReviewManager(context).requestReviewFlow().result
        var answer: () -> Task<ReviewInfo> = { Tasks.forResult(reviewInfo) }
        var launchFails = false
        var requests = 0
            private set
        val launchedOver = mutableListOf<Activity>()

        override fun requestReviewFlow(): Task<ReviewInfo> {
            requests += 1
            return answer()
        }

        @Suppress("ForbiddenVoid") // The Play interface's own Java return type.
        override fun launchReviewFlow(activity: Activity, reviewInfo: ReviewInfo): Task<Void> {
            check(!launchFails) { "Play could not show the card" }
            launchedOver += activity
            return Tasks.forResult<Void>(null)
        }
    }
}
