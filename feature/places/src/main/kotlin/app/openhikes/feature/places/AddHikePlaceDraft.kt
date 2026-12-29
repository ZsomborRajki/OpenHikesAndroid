package app.openhikes.feature.places

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.common.TextBound
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.TrailPlaceSymbol
import java.util.UUID
import kotlinx.serialization.Serializable

/**
 * What of an *Add Place* form outlives the app's process, which Android may end while the camera is
 * in front. The form that comes back is filled from it.
 *
 * It is part of the activity's saved state, so nothing large is in it ([keepDraft]): a photo is only
 * named, its original stays on disk and its preview is drawn from that again, and the two texts are
 * cut to the lengths *Add* stores ([TextBound]), which loses nothing the place would have kept.
 *
 * Whether *Add* has already put the place on the hike is not here either. The hike tells, by
 * [placeId], and it also knows of an *Add* that went on after this was saved.
 *
 * A draft always has a place on Earth and ids that are UUIDs. Saved state that says otherwise is no
 * draft, and [restoredFrom] answers `null` for it.
 *
 * @property photos those still being copied included: the copy may have finished after this was
 *   saved, and its file tells.
 */
@Serializable
internal data class AddHikePlaceDraft(
    val placeId: String,
    val name: String,
    val isNameTyped: Boolean,
    val symbolId: String?,
    val note: String,
    val coordinate: GeoCoordinate,
    val photos: List<Photo>,
    val isPinAnchored: Boolean = false
) {
    init {
        requireId(placeId)
    }

    /** @property id also the name of the photo's file, which is deleted with it. */
    @Serializable
    data class Photo(
        val id: String,
        val capturedAtEpochMillis: Long?,
        val fromCamera: Boolean,
        val assetLocalIdentifier: String?
    ) {
        init {
            requireId(id)
        }

        /** Whether it is on the hike as [stored], which has another id if the hike held the picture before. */
        fun isStoredAs(stored: HikePhoto): Boolean = stored.id == id ||
            (assetLocalIdentifier != null && stored.assetLocalIdentifier == assetLocalIdentifier)
    }

    val photoIds: List<String>
        get() = photos.map { it.id }

    /** The form as it was, its photos still without their previews. */
    fun toForm(): AddHikePlaceUiState = AddHikePlaceUiState(
        symbol = TrailPlaceSymbol.fromStoredId(symbolId),
        stagedPhotos = photos.map { photo ->
            StagedPlacePhoto(
                id = photo.id,
                capturedAtEpochMillis = photo.capturedAtEpochMillis,
                fromCamera = photo.fromCamera,
                assetLocalIdentifier = photo.assetLocalIdentifier
            )
        }
    )

    companion object {
        const val KEY = "app.openhikes.add_place.draft"

        /** The draft Android kept from the process before, or `null` for a form that is opened anew. */
        fun restoredFrom(savedState: SavedStateHandle): AddHikePlaceDraft? = savedState.restoredDraft(KEY, serializer())

        /** Has [draft] asked for whenever Android saves the activity's state, and only then. */
        fun keepIn(savedState: SavedStateHandle, draft: () -> AddHikePlaceDraft) =
            savedState.keepDraft(KEY, serializer(), draft)

        fun of(
            placeId: String,
            form: AddHikePlaceUiState,
            name: PlaceNameDraft,
            note: String,
            coordinate: GeoCoordinate,
            photosBeingCopied: List<StagedPlacePhoto>,
            isPinAnchored: Boolean = false
        ) = AddHikePlaceDraft(
            placeId = placeId,
            name = name.text.cutTo(TextBound.TITLE),
            isNameTyped = name.isNameTyped,
            symbolId = form.symbol?.rawValue,
            note = note.cutTo(TextBound.NOTES),
            coordinate = coordinate,
            isPinAnchored = isPinAnchored,
            photos = (form.stagedPhotos + photosBeingCopied).map { photo ->
                Photo(
                    id = photo.id,
                    capturedAtEpochMillis = photo.capturedAtEpochMillis,
                    fromCamera = photo.fromCamera,
                    assetLocalIdentifier = photo.assetLocalIdentifier
                )
            }
        )

        private fun requireId(id: String) = require(UUID.fromString(id).toString() == id) { "No id: $id" }
    }
}
