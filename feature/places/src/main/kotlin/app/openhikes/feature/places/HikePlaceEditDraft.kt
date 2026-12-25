package app.openhikes.feature.places

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import kotlinx.serialization.Serializable

/**
 * What of an open edit of a saved place outlives the app's process, which Android may end while the
 * hiker looks something up in another app. The edit that comes back is filled from it.
 *
 * As in [AddHikePlaceDraft], the two texts are cut to the lengths *Save* stores ([TextBound]), which
 * loses nothing the place would have kept.
 *
 * Whether the place is still there is not here: the hike tells. On a launch that could not open the
 * library it cannot, and the draft is kept for the next one.
 *
 * @property isBeingSaved whether *Save* had been tapped and not answered yet. It may have gone
 *   through after this was saved, which [isStoredAs] tells.
 */
@Serializable
internal data class HikePlaceEditDraft(
    val name: String,
    val symbolId: String?,
    val note: String,
    val isBeingSaved: Boolean
) {
    val symbol: TrailPlaceSymbol?
        get() = TrailPlaceSymbol.fromStoredId(symbolId)

    /** Whether [place] holds what *Save* would write to it. */
    fun isStoredAs(place: TrailPoint): Boolean = place.symbolKind == symbol &&
        place.name == BoundedText.boundedOrEmpty(name, TextBound.TITLE) &&
        place.note == BoundedText.boundedOrEmpty(note, TextBound.NOTES)

    companion object {
        private const val KEY = "app.openhikes.edit_place.draft"

        /** The edit that was open when the process before ended, or `null` if none was. */
        fun restoredFrom(savedState: SavedStateHandle): HikePlaceEditDraft? =
            savedState.restoredDraft(KEY, serializer())

        /** Keeps what [draft] answers when Android saves the activity's state: `null` while no edit is open. */
        fun keepIn(savedState: SavedStateHandle, draft: () -> HikePlaceEditDraft?) =
            savedState.keepDraft(KEY, serializer(), draft)

        fun of(name: String, symbol: TrailPlaceSymbol?, note: String, isBeingSaved: Boolean) = HikePlaceEditDraft(
            name = name.cutTo(TextBound.TITLE),
            symbolId = symbol?.rawValue,
            note = note.cutTo(TextBound.NOTES),
            isBeingSaved = isBeingSaved
        )
    }
}
