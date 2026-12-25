package app.openhikes.feature.places

import androidx.lifecycle.SavedStateHandle
import androidx.savedstate.SavedState
import androidx.savedstate.read
import androidx.savedstate.savedState
import androidx.savedstate.serialization.decodeFromSavedState
import androidx.savedstate.serialization.encodeToSavedState
import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import kotlinx.serialization.KSerializer

/*
 * How the drafts of a place, [AddHikePlaceDraft] and [HikePlaceEditDraft], are kept in the activity's
 * saved state. Android takes that in one Binder transaction of at most about a megabyte and ends the
 * app over a larger one, so nothing large may be in a draft.
 */

/** Has [draft] asked for whenever Android saves the activity's state, and only then. No draft, nothing kept. */
internal fun <T : Any> SavedStateHandle.keepDraft(key: String, serializer: KSerializer<T>, draft: () -> T?) =
    setSavedStateProvider(key) { draft()?.let { encodeToSavedState(serializer, it) } ?: savedState() }

/** The draft Android kept from the process before, or `null` without one that makes sense. */
internal fun <T : Any> SavedStateHandle.restoredDraft(key: String, serializer: KSerializer<T>): T? = runCatching {
    get<SavedState>(key)?.takeUnless { saved -> saved.read { isEmpty() } }
        ?.let { saved -> decodeFromSavedState(serializer, saved) }
}.getOrNull()

/** Cut to the length a place stores. Text within [bound] stays as typed, a space at its end included. */
internal fun String.cutTo(bound: TextBound): String =
    if (BoundedText.fits(this, bound)) this else BoundedText.boundedOrEmpty(this, bound)
