package app.openhikes.review

import android.app.Activity
import android.content.Context
import app.openhikes.core.common.AppReviewPrompt
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.MainDispatcher
import app.openhikes.core.model.AppReviewMoment
import com.google.android.play.core.review.ReviewInfo
import com.google.android.play.core.review.ReviewManager
import com.google.android.play.core.review.ReviewManagerFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * [AppReviewPrompt] over Google Play's in-app review, the Play review library's card that rates
 * the app without leaving it, standing over the screen in front ([ScreenInFront]).
 *
 * The only class that touches the Play review library (`com.google.android.play.core.review`),
 * whose answers arrive as Play services tasks. Play decides everything past the request: it keeps
 * its own quota (the only pacing, as on iOS), may show nothing, and never says whether the hiker
 * rated, so nothing here waits on it or tells anyone how it went. Google asks that no question be
 * put in front of the card and that no button ask for it; the app does neither.
 *
 * Asks nothing, silently and without a crash:
 * - under a UI-test launch ([app.openhikes.core.common.LaunchConfig.isUiTesting]), so a test never
 *   reaches Play (test graphs also bind a fake in this class's place);
 * - when the activity lacks focus or a form is open, both when asking and when Play answers;
 * - on a phone without the official Play Store, or whenever Play refuses or the request fails:
 *   the request then completes unsuccessfully, or the library throws, and both end here.
 *
 * The library's only gate before it asks is whether the official Play Store app is installed and
 * enabled; it never checks where this copy came from. So a debug or sideloaded copy on a phone
 * with Play asks the Play Store app the same way as one installed from Play, and Play alone decides
 * whether to show anything for it.
 */
@Singleton
class PlayAppReviewPrompt internal constructor(
    private val screenInFront: ScreenInFront,
    private val launchConfigHolder: LaunchConfigHolder,
    private val applicationScope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher,
    createReviewManager: () -> ReviewManager
) : AppReviewPrompt {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        screenInFront: ScreenInFront,
        launchConfigHolder: LaunchConfigHolder,
        @ApplicationScope applicationScope: CoroutineScope,
        @MainDispatcher mainDispatcher: CoroutineDispatcher
    ) : this(
        screenInFront = screenInFront,
        launchConfigHolder = launchConfigHolder,
        applicationScope = applicationScope,
        mainDispatcher = mainDispatcher,
        createReviewManager = { ReviewManagerFactory.create(context) }
    )

    /** Made on the first moment, so a launch that never asks never touches Play. Main thread only. */
    private val reviewManager: ReviewManager? by lazy(LazyThreadSafetyMode.NONE) {
        try {
            createReviewManager()
        } catch (_: RuntimeException) {
            null
        }
    }

    override fun ask(moment: AppReviewMoment) {
        if (launchConfigHolder.current.value.isUiTesting) return
        applicationScope.launch(mainDispatcher) { askOverScreenInFront() }
    }

    private fun askOverScreenInFront() {
        val asker = screenInFront.activityForReview ?: return
        val manager = reviewManager ?: return
        try {
            manager.requestReviewFlow().addOnCompleteListener { request ->
                // The answer comes back on the main thread; the card stands only over the screen
                // that asked, and only while it is still in front.
                val inFront = screenInFront.activityForReview
                if (request.isSuccessful && inFront === asker) {
                    launchOver(manager, inFront, request.result)
                }
            }
        } catch (_: RuntimeException) {
            // Play could not be asked; there is nothing to show and nothing to tell.
        }
    }

    private fun launchOver(manager: ReviewManager, activity: Activity, reviewInfo: ReviewInfo) {
        try {
            // Its completion says nothing about whether the hiker rated, so nobody listens for it.
            manager.launchReviewFlow(activity, reviewInfo)
        } catch (_: RuntimeException) {
            // As for a refused request: nothing shows.
        }
    }
}
