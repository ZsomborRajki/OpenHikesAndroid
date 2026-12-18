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
    private var resumed: WeakReference<Activity>? = null

    /** The activity in front, or `null` when none of the app's screens is. */
    val activity: Activity?
        @MainThread get() = resumed?.get()?.takeUnless { it.isFinishing || it.isDestroyed }

    /** Follows [activity]'s lifecycle for as long as it lives. */
    @MainThread
    fun follow(activity: ComponentActivity) {
        activity.lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onResume(owner: LifecycleOwner) {
                    resumed = WeakReference(activity)
                }

                override fun onPause(owner: LifecycleOwner) {
                    if (resumed?.get() === activity) resumed = null
                }
            }
        )
    }
}
