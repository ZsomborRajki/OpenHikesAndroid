package app.openhikes.releasetest

/** What the journey does about an error dialog of Android's ([ErrorDialogDecision]). */
sealed interface ErrorDialogVerdict {
    /** No error dialog of Android's: carry on. */
    data object Ignore : ErrorDialogVerdict

    /** Another app's dialog: tap [buttonId] and carry on. */
    data class Dismiss(val buttonId: String, val title: String) : ErrorDialogVerdict

    /** The app's own dialog, or one that cannot be told apart from it: the journey fails. */
    data class Fail(val message: String) : ErrorDialogVerdict
}

/** A node of a window as UiAutomator reads it. */
data class WindowNode(val resourceId: String?, val text: String?)

/**
 * Whose error dialog is up, and so what the journey does about it. Android draws these dialogs
 * itself, in the system's own window (package `android`), for any process: its buttons are
 * `android:id/aerr_*` (Wait, `aerr_wait`, only when a process is not responding), and only its
 * title (`android:id/alertTitle`) names the process, by its app's label in the device's language.
 * So the dialog is recognized by its ids, never by its English words, and it is the app's own
 * when the title holds the app's label (or, for a process with none, its package name).
 *
 * A dialog whose title cannot be read could be the app's, so it fails the journey rather than be
 * dismissed: one with no title, a title cut short (an ellipsis can hide the label), or two error
 * dialogs at once, whose buttons share their ids, so a tap meant for another app's Wait could land
 * on the app's own.
 */
object ErrorDialogDecision {
    const val SYSTEM_PACKAGE = "android"
    const val TITLE_ID = "android:id/alertTitle"
    const val ERROR_ID_PREFIX = "android:id/aerr_"
    const val WAIT_ID = "android:id/aerr_wait"
    const val CLOSE_ID = "android:id/aerr_close"

    fun decide(
        windowPackage: String?,
        nodes: List<WindowNode>,
        appLabel: String,
        appPackage: String
    ): ErrorDialogVerdict {
        val ids = nodes.mapNotNullTo(HashSet()) { node -> node.resourceId }
        if (windowPackage != SYSTEM_PACKAGE || ids.none { id -> id.startsWith(ERROR_ID_PREFIX) }) {
            return ErrorDialogVerdict.Ignore
        }
        val isNotResponding = WAIT_ID in ids
        val kind = if (isNotResponding) "isn't responding" else "keeps stopping"
        val titles = nodes.filter { node -> node.resourceId == TITLE_ID }.map { node -> node.text.orEmpty() }
        val isStacked = titles.size > 1 || nodes.count { node -> node.resourceId == CLOSE_ID } > 1
        val title = titles.singleOrNull()?.takeIf { it.isNotBlank() && !it.looksCutShort() }
        return when {
            isStacked -> ErrorDialogVerdict.Fail(
                "Android showed more than one dialog at once (${titles.joinToString { "\"$it\"" }}), " +
                    "so a dismissal could land on $appPackage's"
            )
            title == null -> ErrorDialogVerdict.Fail(
                "Android showed an error dialog (\"$kind\") whose title could not be read " +
                    "(${titles.joinToString { "\"$it\"" }}), so it may be $appPackage's"
            )
            appLabel in title || appPackage in title -> ErrorDialogVerdict.Fail(
                "$appPackage $kind: Android showed \"$title\""
            )
            isNotResponding -> ErrorDialogVerdict.Dismiss(WAIT_ID, title)
            CLOSE_ID in ids -> ErrorDialogVerdict.Dismiss(CLOSE_ID, title)
            else -> ErrorDialogVerdict.Fail("Android showed \"$title\" with no button that closes it")
        }
    }

    private fun String.looksCutShort(): Boolean = contains('…') || contains("...")
}
