package app.openhikes.review

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.annotation.MainThread
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.lang.ref.WeakReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which of the app's screens the hiker is looking at, for Google Play's rating card to stand over.
 *
 * An activity [follow]s here is in front from its resume to its pause, and held weakly, so a
 * moment that comes while the phone is in a pocket, or after the app went to the background, finds
 * no screen in front and asks nothing. Read and written on the main thread only.
 */
@Singleton
class ScreenInFront @Inject constructor() {
    private class Screen(val activity: Activity, val isFormOpen: () -> Boolean)

    private var resumed: WeakReference<Screen>? = null

    /**
     * A dialog takes window focus without pausing its activity. Check focus and the live stack
     * again when Play answers, since an edit or a question can open while the request is away.
     */
    val activityForReview: Activity?
        @MainThread get() {
            val screen = resumed?.get() ?: return null
            return screen.activity.takeIf {
                !it.isFinishing && !it.isDestroyed && it.hasWindowFocus() && !screen.isFormOpen()
            }
        }

    /** Only the activity's lifecycle owns the screen and its form lookup. */
    @MainThread
    fun follow(activity: ComponentActivity, isFormOpen: () -> Boolean) {
        val screen = Screen(activity, isFormOpen)
        activity.lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onResume(owner: LifecycleOwner) {
                    resumed = WeakReference(screen)
                }

                override fun onPause(owner: LifecycleOwner) {
                    if (resumed?.get() === screen) resumed = null
                }
            }
        )
    }
}
