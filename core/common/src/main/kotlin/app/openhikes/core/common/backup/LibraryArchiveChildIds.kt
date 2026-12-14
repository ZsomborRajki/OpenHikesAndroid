package app.openhikes.core.common.backup

/** Which kind of record inside a hike an id names; each kind is its own table of global row keys. */
enum class ArchivedChildKind {
    PLACE,
    WALK,
    PHOTO
}

/**
 * Gives a restored hike's places, walks, and photos ids no other row on the phone already uses.
 */
object LibraryArchiveChildIds {
    /**
     * [hike] with a fresh id from [newId] for every place, walk, and photo whose id is unsafe,
     * repeated within the hike, or already [isTaken] on this phone, and photos re-filed under their
     * place's new id. Ids are global row keys, so a restore must never reuse one another hike owns.
     */
    fun withUniqueChildIds(
        hike: ArchivedHike,
        isTaken: (ArchivedChildKind, String) -> Boolean,
        newId: () -> String
    ): ArchivedHike {
        val assigner = Assigner(isTaken, newId)
        val placeIdMap = HashMap<String, String>()
        val places = hike.places.map { place ->
            val id = assigner.assign(ArchivedChildKind.PLACE, place.id)
            placeIdMap.putIfAbsent(place.id, id)
            place.copy(id = id)
        }
        val walks = hike.walks.map { walk -> walk.copy(id = assigner.assign(ArchivedChildKind.WALK, walk.id)) }
        val photos = hike.photos.map { photo ->
            photo.copy(
                id = assigner.assign(ArchivedChildKind.PHOTO, photo.id),
                placeId = photo.placeId?.let(placeIdMap::get)
            )
        }
        return hike.copy(places = places, walks = walks, photos = photos)
    }

    private class Assigner(
        private val isTaken: (ArchivedChildKind, String) -> Boolean,
        private val newId: () -> String
    ) {
        private val used = HashMap<ArchivedChildKind, MutableSet<String>>()

        fun assign(kind: ArchivedChildKind, id: String): String {
            val usedOfKind = used.getOrPut(kind) { HashSet() }
            fun isFree(candidate: String) = candidate !in usedOfKind && !isTaken(kind, candidate)
            val assigned = if (LibraryArchiveSanitizer.isSafeId(id) && isFree(id)) {
                id
            } else {
                generateSequence { newId() }.first(::isFree)
            }
            usedOfKind.add(assigned)
            return assigned
        }
    }
}
