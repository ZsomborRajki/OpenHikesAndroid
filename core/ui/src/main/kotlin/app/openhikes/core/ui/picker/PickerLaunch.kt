package app.openhikes.core.ui.picker

import android.content.ActivityNotFoundException
import androidx.activity.result.ActivityResultLauncher

/**
 * Opens one of Android’s pickers, for a file, a place to save one, or photos, and calls
 * [onUnavailable] when none opens. Every picker the app has is opened through this, because calling
 * [ActivityResultLauncher.launch] bare ends the app on a phone that cannot open it (#771).
 *
 * Two failures are expected, and only they are caught:
 * - [ActivityNotFoundException]: no app on the phone has the picker, as when a work profile turned
 *   it off.
 * - [SecurityException]: an app has it, but Android does not let OpenHikes start it.
 *
 * Anything else is a fault of the app’s own and is not hidden.
 *
 * Both come before this returns, and the launcher’s own callback is then never called. So
 * [onUnavailable] tells the hiker, and also ends whatever the screen began for the pick: nothing
 * else will. It says nothing of a picker that did open. An app that fails while a picked file or
 * photo is read from it does so later, where it is read.
 */
fun <I> ActivityResultLauncher<I>.launchPicker(input: I, onUnavailable: () -> Unit) {
    try {
        launch(input)
    } catch (_: ActivityNotFoundException) {
        onUnavailable()
    } catch (_: SecurityException) {
        onUnavailable()
    }
}
