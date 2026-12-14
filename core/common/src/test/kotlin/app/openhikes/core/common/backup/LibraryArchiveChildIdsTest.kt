package app.openhikes.core.common.backup

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LibraryArchiveChildIdsTest {
    @Test
    fun givesFreshIdsToChildrenWhoseIdsAreUnsafeRepeatedOrTakenAndRefilesTheirPhotos() {
        val hike = baseHike().copy(
            places = listOf(
                ArchivedPlace(id = "osm-node-1", latitude = 47.0, longitude = 8.0),
                ArchivedPlace(id = "osm-node-1", latitude = 47.1, longitude = 8.1),
                ArchivedPlace(id = "own", latitude = 47.2, longitude = 8.2)
            ),
            walks = listOf(
                ArchivedWalk(
                    id = "bad/id",
                    startedAtEpochMillis = 0L,
                    endedAtEpochMillis = 1L,
                    distanceMeters = 1.0,
                    durationSeconds = 1.0
                )
            ),
            photos = listOf(
                ArchivedPhoto(id = "photo-1", capturedAtEpochMillis = 0L, placeId = "osm-node-1"),
                ArchivedPhoto(id = "photo-2", capturedAtEpochMillis = 0L, placeId = "own")
            )
        )
        var counter = 0

        val unique = LibraryArchiveChildIds.withUniqueChildIds(
            hike = hike,
            isTaken = { kind, id -> kind == ArchivedChildKind.PLACE && id == "osm-node-1" || id == "fresh-1" },
            newId = { "fresh-${++counter}" }
        )

        assertThat(unique.places.map { it.id }).containsExactly("fresh-2", "fresh-3", "own").inOrder()
        assertThat(unique.walks.single().id).isEqualTo("fresh-4")
        assertThat(unique.photos.map { it.id }).containsExactly("photo-1", "photo-2").inOrder()
        assertThat(unique.photos.map { it.placeId }).containsExactly("fresh-2", "own").inOrder()
    }

    @Test
    fun keepsIdsThatOnlyRepeatAcrossDifferentKindsOfRecord() {
        val hike = baseHike().copy(
            places = listOf(ArchivedPlace(id = "same", latitude = 47.0, longitude = 8.0)),
            photos = listOf(ArchivedPhoto(id = "same", capturedAtEpochMillis = 0L, placeId = "same"))
        )

        val unique = LibraryArchiveChildIds.withUniqueChildIds(hike, isTaken = { _, _ -> false }, newId = { "fresh" })

        assertThat(unique).isEqualTo(hike)
    }

    private fun baseHike() = ArchivedHike(
        id = "hike-1",
        title = "Ridge",
        distanceMeters = 1_000.0,
        dateEpochMillis = 0L
    )
}
