package app.openhikes.core.location

import android.content.Intent
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LiveUpdateActionTarget

/**
 * What *Resume* on a hike reminder opens: `:app`'s non-exported command activity, the way the Quick
 * Settings tile and the launcher shortcuts ask for something.
 *
 * The button opens a screen rather than sending a broadcast, as *Pause* does, because Android lets
 * neither a receiver nor a service open one after a tap on a notification. Resume may have to: a
 * reminder outlives the process that posted it, and by the time it is tapped the outing may be over,
 * unsaved, or without location access, which only the app's own screen can say. It also starts the
 * location service with the app in front. The price is that a locked phone asks to be unlocked
 * first. While the process lives, the ongoing notification's own Resume asks for neither.
 */
fun interface HikeReminderResumeScreen {
    /** The activity to open. */
    fun activity(): Intent

    /** The activity to open for a reminder about [target], named in the intent for [targetOf] to read. */
    fun intentFor(target: LiveUpdateActionTarget?): Intent =
        if (target == null) activity() else NotificationActionDispatch.writeTarget(activity(), target)

    companion object {
        /** The outing the reminder behind [intent] is about, or `null` when it names none. */
        fun targetOf(intent: Intent): LiveUpdateActionTarget? = NotificationActionDispatch.readTarget(intent)
    }
}

/** The screen that tells the hiker what became of a *Resume* tapped on a reminder. */
sealed interface HikeReminderLanding {
    /** The recording screen: the recording goes on, or the screen says why it does not. */
    data object Recording : HikeReminderLanding

    /**
     * The page of the followed trail, or of the hike the recording was saved as. With
     * [isResumeRefused] the walk is still paused for a reason the page itself does not tell.
     */
    data class Hike(val hikeId: HikeId, val isResumeRefused: Boolean = false) : HikeReminderLanding
}
