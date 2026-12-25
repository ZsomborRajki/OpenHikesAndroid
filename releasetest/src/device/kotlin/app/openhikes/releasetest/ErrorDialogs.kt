package app.openhikes.releasetest

import android.util.Log
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

/**
 * Android's own error dialogs, which can come up over the app at any step: a slow emulator's
 * System UI or launcher "isn't responding", or another process "keeps stopping". UiAutomator
 * searches only the active window, and the dialog holds it, so every wait of the journey
 * ([waitFor]) checks for one before each look, and [ErrorDialogDecision] says what to do about it.
 *
 * Another app's dialog is dismissed and the journey carries on; each dismissal is logged under
 * [LOG_TAG] and counted in [report], so a failure later on says the device was struggling. The
 * app's own dialog fails the journey at once: a minified app that stops responding or crashes is
 * exactly what the journey is for.
 */
class ErrorDialogs(
    private val device: UiDevice,
    private val appPackage: String,
    private val crashLog: AppCrashLog,
    appLabel: () -> String
) {
    private val appLabel by lazy(appLabel)
    private val dismissed = mutableListOf<String>()

    /**
     * Looks again each time UiAutomator polls until [look] finds something other than null or
     * false, which it returns, dealing with an error dialog over the screen before each look.
     */
    fun <T> waitFor(timeoutMillis: Long, look: () -> T): T = device.wait(
        Condition<UiDevice, T> {
            handle()
            look()
        },
        timeoutMillis
    )

    /**
     * Dismisses another app's error dialog when one is up; fails when it is the app's own. A dialog
     * that goes while it is read or tapped is looked at again at the next poll, rather than failing
     * the step with a stale node.
     */
    private fun handle() {
        try {
            decideAndAct()
        } catch (_: StaleObjectException) {
            Log.i(LOG_TAG, "An error dialog went while it was read; looking again")
        }
    }

    private fun decideAndAct() {
        val nodes = device.findObjects(DIALOG_NODES)
        if (nodes.isEmpty()) return
        val verdict = ErrorDialogDecision.decide(
            windowPackage = nodes.first().applicationPackage,
            nodes = nodes.map { node -> WindowNode(node.resourceName, node.text) },
            appLabel = appLabel,
            appPackage = appPackage
        )
        when (verdict) {
            ErrorDialogVerdict.Ignore -> Unit
            is ErrorDialogVerdict.Fail -> throw AssertionError(verdict.message + crashLog.report() + report())
            is ErrorDialogVerdict.Dismiss -> dismiss(verdict)
        }
    }

    /** The dialogs dismissed so far, ready to append to a failure message, or nothing. */
    fun report(): String = dismissed
        .takeIf { it.isNotEmpty() }
        ?.joinToString(prefix = "\nDismissed ${dismissed.size} error dialog(s) of other apps on the way: ") { title ->
            "\"$title\""
        }
        .orEmpty()

    private fun dismiss(verdict: ErrorDialogVerdict.Dismiss) {
        // The dialog can go on its own between the look and the tap.
        val button = By.pkg(ErrorDialogDecision.SYSTEM_PACKAGE).res(verdict.buttonId)
        device.findObject(button)?.click()
        dismissed += verdict.title
        Log.w(LOG_TAG, "Dismissed \"${verdict.title}\" with ${verdict.buttonId} (${dismissed.size} so far)")
        device.wait(Until.gone(button), GONE_TIMEOUT_MILLIS)
    }

    private companion object {
        // The dialog's title and buttons, in the system's own window.
        val DIALOG_NODES: BySelector = By.pkg(ErrorDialogDecision.SYSTEM_PACKAGE).res(
            Pattern.compile(
                Pattern.quote(ErrorDialogDecision.TITLE_ID) + "|" +
                    Pattern.quote(ErrorDialogDecision.ERROR_ID_PREFIX) + "\\w+"
            )
        )
        const val GONE_TIMEOUT_MILLIS = 5_000L

        // The tag DumpScreenOnFailure writes under, so one search of the log finds both.
        const val LOG_TAG = "ReleaseJourney"
    }
}
