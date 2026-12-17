package app.openhikes.feature.hikes

import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GpxImportReportTest {
    @Test
    fun aOneTrackFileThatLeftNothingOutHasNothingToSay() {
        assertThat(GpxImportReport.of(GpxImportResult.Success(importedHikes = listOf(hike("a"))))).isNull()
    }

    @Test
    fun aOneTrackFileSaysWhatItsCapsLeftOutEachOnItsOwn() {
        val report = GpxImportReport.of(
            GpxImportResult.Success(
                importedHikes = listOf(hike("a")),
                placesPastLimit = 1,
                photoMarkersPastLimit = 3
            )
        )

        assertThat(report).isEqualTo(
            GpxImportReport(importedCount = 1, offeredTrackCount = 1, placesPastLimit = 1, photoMarkersPastLimit = 3)
        )
        assertThat(report?.leavesSomethingOut).isTrue()
    }

    @Test
    fun aRestoredArchiveSaysWhichPhotosItLeftOut() {
        val report = GpxImportReport.of(GpxImportResult.Success(importedHikes = listOf(hike("a")), photosLeftOut = 2))

        assertThat(report).isEqualTo(GpxImportReport(importedCount = 1, offeredTrackCount = 1, photosLeftOut = 2))
        assertThat(report?.leavesSomethingOut).isTrue()
    }

    @Test
    fun aFileThatAskedWhichTracksToKeepNeverRepeatsWhatItsChoiceAlreadySaid() {
        // The choice's own note said which waypoints lay on no track and what the caps would cut,
        // before the hiker confirmed it: the outcome only says how many of the tracks became hikes.
        val report = GpxImportReport.of(
            GpxImportResult.Success(
                importedHikes = listOf(hike("a"), hike("b")),
                offeredTrackCount = 3,
                waypointsOffTrack = 1,
                placesPastLimit = 4,
                photoMarkersPastLimit = 5
            )
        )

        assertThat(report).isEqualTo(GpxImportReport(importedCount = 2, offeredTrackCount = 3))
        assertThat(report?.leavesSomethingOut).isFalse()
    }

    @Test
    fun anImportThatKeptNothingHasNothingToSay() {
        val report = GpxImportReport.of(
            GpxImportResult.Success(importedHikes = emptyList(), offeredTrackCount = 3, placesPastLimit = 4)
        )

        assertThat(report).isNull()
    }

    private fun hike(id: String) = HikeSummary(id = HikeId(id), title = id, distanceMeters = 0.0, dateEpochMillis = 0L)
}
