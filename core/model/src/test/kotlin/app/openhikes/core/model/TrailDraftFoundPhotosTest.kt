package app.openhikes.core.model

import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailDraftFoundPhotosTest {
    @Test
    fun aPhotoWithoutAFilePositionLicenseOrSourceIsNotShownButOneWithoutAnAuthorIs() {
        assertTrue(TrailDraftFoundPhotos.isUsable(photo(1)))
        assertTrue(TrailDraftFoundPhotos.isUsable(photo(2).copy(credit = photo(2).credit.copy(author = null))))
        assertFalse(TrailDraftFoundPhotos.isUsable(photo(3).copy(localFilePath = null)))
        assertFalse(TrailDraftFoundPhotos.isUsable(photo(4).copy(localFilePath = " ")))
        assertFalse(TrailDraftFoundPhotos.isUsable(photo(5).copy(coordinate = GeoCoordinate(0.0, 0.0))))
        val noLicense = photo(6).credit.copy(license = photo(6).credit.license.copy(name = " "))
        assertFalse(TrailDraftFoundPhotos.isUsable(photo(6).copy(credit = noLicense)))
        val noSource = photo(7).credit.copy(license = photo(7).credit.license.copy(sourceUrl = ""))
        assertFalse(TrailDraftFoundPhotos.isUsable(photo(7).copy(credit = noSource)))
    }

    @Test
    fun aSearchAddsOnlyThePhotosNotHeldYetEachOnceInCommonsOrder() {
        val held = listOf(photo(1), photo(2))
        val found = listOf(photo(3), photo(2), photo(4), photo(3), photo(5).copy(localFilePath = null))

        val unknown = TrailDraftFoundPhotos.unknown(held, found)

        assertEquals(listOf(3, 4), unknown.map { it.pageId })
    }

    @Test
    fun theOldestPhotosGoFirstSoTheAreaJustSearchedAlwaysShows() {
        val held = (1..47).map(::photo)
        val added = (48..52).map(::photo)

        val kept = TrailDraftFoundPhotos.kept(held, added)

        assertEquals(TrailDraftFoundPhotos.MAXIMUM_HELD, kept.size)
        assertEquals(5, kept.first().pageId)
        assertEquals((48..52).toList(), kept.takeLast(5).map { it.pageId })
    }

    @Test
    fun photosTakenAtOneSpotShareAPinAndOthersKeepTheirOwn() {
        val here = GeoCoordinate(46.5, 8.0)
        val together = listOf(
            photo(1, here),
            photo(2, GeoCoordinate(46.50005, 8.0)),
            photo(3, GeoCoordinate(46.5, 8.00005))
        )
        val apart = photo(4, GeoCoordinate(46.51, 8.0))

        val spots = TrailDraftFoundPhotos.spots(together + apart)

        assertEquals(listOf(3, 1), spots.map { it.count })
        assertEquals(listOf(1, 2, 3), spots.first().photos.map { it.pageId })
    }

    @Test
    fun saveKeepsOnlyThePhotosTheLinePassesPinnedOntoItInWalkingOrder() {
        val route = listOf(
            RouteCoordinate(latitude = 46.5, longitude = 8.0),
            RouteCoordinate(latitude = 46.5, longitude = 8.01)
        )
        val far = photo(1, GeoCoordinate(46.52, 8.005))
        val late = photo(2, GeoCoordinate(46.5001, 8.008))
        val early = photo(3, GeoCoordinate(46.4999, 8.002))

        val kept = TrailDraftFoundPhotos.onTheLine(listOf(far, late, early), route)

        assertEquals(listOf(3, 2), kept.map { it.pageId })
        kept.forEach { photo ->
            assertEquals(46.5, photo.coordinate.latitude, LINE_TOLERANCE_DEGREES)
            assertTrue((photo.distanceAlongRouteMeters ?: -1.0) > 0.0)
        }
        assertTrue(kept[0].distanceAlongRouteMeters!! < kept[1].distanceAlongRouteMeters!!)
        assertEquals(early.credit, kept[0].credit)
        assertEquals(early.localFilePath, kept[0].localFilePath)
    }

    @Test
    fun aMeasurementNoLongerWantedStopsBeforeTheNextPhoto() {
        val route = listOf(
            RouteCoordinate(latitude = 46.5, longitude = 8.0),
            RouteCoordinate(latitude = 46.5, longitude = 8.01)
        )
        var checks = 0

        assertThrows(CancellationException::class.java) {
            TrailDraftFoundPhotos.onTheLine((1..5).map(::photo), route) {
                checks += 1
                if (checks == 2) throw CancellationException()
            }
        }

        assertEquals(2, checks)
    }

    @Test
    fun aLineNotDrawnYetKeepsNoPhotos() {
        val route = listOf(RouteCoordinate(latitude = 46.5, longitude = 8.0))

        assertEquals(emptyList<CommonsTrailPhoto>(), TrailDraftFoundPhotos.onTheLine(listOf(photo(1)), route))
    }

    private fun photo(pageId: Int, coordinate: GeoCoordinate = GeoCoordinate(46.5 + pageId * 0.001, 8.0)) =
        CommonsTrailPhoto(
            id = "commons-$pageId",
            pageId = pageId,
            coordinate = coordinate,
            capturedAtEpochMillis = 1_700_000_000_000L,
            thumbnailUrl = "https://upload.wikimedia.org/thumb/$pageId.jpg",
            credit = CommonsPhotoCredit(
                author = "Clara Berg",
                license = CommonsPhotoLicense(
                    name = "CC BY-SA 4.0",
                    url = "https://creativecommons.org/licenses/by-sa/4.0/",
                    sourceUrl = "https://commons.wikimedia.org/wiki/File:Photo_$pageId.jpg"
                )
            ),
            localFilePath = "/staging/area-$pageId.jpg"
        )

    private companion object {
        const val LINE_TOLERANCE_DEGREES = 0.00001
    }
}
