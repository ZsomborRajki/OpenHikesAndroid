package app.openhikes

import android.content.Intent
import androidx.test.core.app.ActivityScenario

/**
 * Delivers [intent] to the running [MainActivity] as the system does for a launcher shortcut or an
 * `openhikes://` link, then gives the activity back its launch intent. ActivityScenario recognizes
 * its activity by that intent, so without it `close()` waits for a destroy it never sees.
 */
internal fun ActivityScenario<MainActivity>.deliverNewIntentKeepingLaunchIntent(intent: Intent) {
    onActivity { activity ->
        val launchIntent = activity.intent
        activity.deliverNewIntent(intent)
        activity.intent = launchIntent
    }
}
