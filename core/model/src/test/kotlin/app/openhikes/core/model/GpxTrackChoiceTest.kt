package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GpxTrackChoiceTest {
    private val limits = GpxImportLimits(maxPlaces = 4)

    @Test
    fun keepingReturnsChosenTracksInFileOrderWhateverOrderTheyWereAnswered() {
        val contents = GpxFileContents(
            tracks = listOf(fileTrack("Mon", placeOffsets = listOf(0)), fileTrack("Tue"), fileTrack("Wed"))
        )

        val kept = contents.keeping(listOf(2, 0, 2, 7), limits)

        assertThat(kept.map { it.name }).containsExactly("Mon", "Wed").inOrder()
    }

    @Test
    fun aTrackLeftOutSpendsNoneOfTheCap() {
        val contents = GpxFileContents(
            tracks = listOf(
                fileTrack("Mon", placeOffsets = listOf(0, 1, 2, 3)),
                fileTrack("Tue", placeOffsets = listOf(4, 5))
            )
        )

        assertThat(contents.keeping(listOf(1), limits).single().places.map { it.name })
            .containsExactly("Tue 4", "Tue 5")
            .inOrder()
        assertThat(contents.keeping(listOf(0, 1), limits).map { it.places.size }).containsExactly(4, 0).inOrder()
    }

    @Test
    fun theCutFollowsTheFilesOrderAcrossTracksNotTheTracksOrder() {
        val contents = GpxFileContents(
            tracks = listOf(
                fileTrack("Odd", placeOffsets = listOf(1, 3, 5, 7)),
                fileTrack("Even", placeOffsets = listOf(0, 2, 4, 6))
            )
        )

        val kept = contents.keeping(listOf(0, 1), limits)

        assertThat(kept[0].places.map { it.name }).containsExactly("Odd 1", "Odd 3").inOrder()
        assertThat(kept[1].places.map { it.name }).containsExactly("Even 0", "Even 2").inOrder()
    }

    @Test
    fun photoMarkersAreCutTheSameWay() {
        val contents = GpxFileContents(
            tracks = listOf(
                fileTrack("Mon", photoOffsets = listOf(0, 1, 2)),
                fileTrack("Tue", photoOffsets = listOf(3, 4, 5))
            )
        )

        // Photo markers spend their own cap, not the places' one.
        val photoLimits = GpxImportLimits(maxPlaces = 1, maxPhotos = 4)
        assertThat(contents.keeping(listOf(0, 1), photoLimits).map { it.photos.size }).containsExactly(3, 1).inOrder()
    }

    @Test
    fun questionCountsPlacesPastTheCapOnTheTicksAlone() {
        val question = GpxTrackChoiceQuestion(
            fileName = "week.gpx",
            tracks = listOf(option(0, placeCount = 3), option(1, placeCount = 2), option(2, placeCount = 0)),
            maxPlaces = 4
        )

        assertThat(question.allTrackIndices).containsExactly(0, 1, 2).inOrder()
        assertThat(question.placesPastLimit(setOf(0, 1, 2))).isEqualTo(1)
        assertThat(question.placesPastLimit(setOf(1, 2))).isEqualTo(0)
        assertThat(question.placesPastLimit(emptySet())).isEqualTo(0)
    }

    private fun fileTrack(name: String, placeOffsets: List<Int> = emptyList(), photoOffsets: List<Int> = emptyList()) =
        GpxFileTrack(
            track = GpxTrack(
                name = name,
                trackDescription = null,
                author = null,
                keywords = null,
                startTimeEpochMillis = null,
                route = listOf(RouteCoordinate(47.0, 12.0), RouteCoordinate(47.001, 12.0)),
                distanceMeters = 111.0,
                places = placeOffsets.map { GpxWaypoint(coordinate = GeoCoordinate(47.0, 12.0), name = "$name $it") },
                photos = photoOffsets.map {
                    GpxPhotoWaypoint(coordinate = GeoCoordinate(47.0, 12.0), capturedAtEpochMillis = it.toLong())
                }
            ),
            placeOffsets = placeOffsets,
            photoOffsets = photoOffsets
        )

    private fun option(index: Int, placeCount: Int = 0) = GpxTrackOption(
        index = index,
        title = "Track ${index + 1}",
        distanceMeters = 1_000.0,
        pointCount = 2,
        placeCount = placeCount
    )
}
