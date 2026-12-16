package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailStopRole
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapTrailDraftOverlayTest {
    private val south = GeoCoordinate(47.7180, 12.8300)
    private val aside = GeoCoordinate(47.7200, 12.8350)
    private val north = GeoCoordinate(47.7220, 12.8300)
    private val heldAt = GeoCoordinate(47.7170, 12.8280)

    private fun triangle(returnsToStart: Boolean, held: Int?): MapTrailDraftOverlay {
        val points = listOf(south, aside, north)
        val pins = points.mapIndexed { index, point ->
            MapTrailDraftPin(
                id = "p$index",
                index = index,
                coordinate = point,
                role = TrailStopRole.of(index, points.size, returnsToStart),
                label = "",
                badgeText = ""
            )
        }
        val pairs = points.zipWithNext() + if (returnsToStart) listOf(north to south) else emptyList()
        val legs = pairs.mapIndexed { index, (from, to) ->
            MapTrailDraftLeg(
                id = "l$index",
                ends = TrailLegEnds(from, to),
                coordinates = listOf(from, to),
                snap = TrailLegSnap.Snapped
            )
        }
        return MapTrailDraftOverlay(
            legs = legs,
            pins = pins,
            draggedPinIndex = held,
            draggedCoordinate = held?.let { heldAt },
            returnsToStart = returnsToStart
        )
    }

    @Test
    fun nothingBendsWhileNoPinIsHeld() {
        val overlay = triangle(returnsToStart = true, held = null)

        assertThat(overlay.legs.indices.map { overlay.bentLegEnds(it) }).containsExactly(null, null, null)
    }

    @Test
    fun holdingAStopBendsTheLegsOnEitherSideOfIt() {
        val overlay = triangle(returnsToStart = false, held = 1)

        assertThat(overlay.bentLegEnds(0)).containsExactly(south, heldAt).inOrder()
        assertThat(overlay.bentLegEnds(1)).containsExactly(heldAt, north).inOrder()
    }

    @Test
    fun holdingTheStartOfAnOpenRouteBendsOnlyItsFirstLeg() {
        val overlay = triangle(returnsToStart = false, held = 0)

        assertThat(overlay.bentLegEnds(0)).containsExactly(heldAt, aside).inOrder()
        assertThat(overlay.bentLegEnds(1)).isNull()
    }

    @Test
    fun holdingTheStartOfALoopAlsoBendsTheWayBack() {
        val overlay = triangle(returnsToStart = true, held = 0)

        assertThat(overlay.bentLegEnds(0)).containsExactly(heldAt, aside).inOrder()
        assertThat(overlay.bentLegEnds(1)).isNull()
        assertThat(overlay.bentLegEnds(2)).containsExactly(north, heldAt).inOrder()
    }

    @Test
    fun holdingTheLastStopOfALoopKeepsTheWayBackJoinedToTheStart() {
        val overlay = triangle(returnsToStart = true, held = 2)

        assertThat(overlay.bentLegEnds(0)).isNull()
        assertThat(overlay.bentLegEnds(1)).containsExactly(aside, heldAt).inOrder()
        assertThat(overlay.bentLegEnds(2)).containsExactly(heldAt, south).inOrder()
    }

    @Test
    fun previewLinePartitionsIntoDedicatedBucketOnlyWhenAtLeastTwoPointsAndNotDragging() {
        val preview = listOf(north, heldAt)
        val withPreview = triangle(returnsToStart = false, held = null).copy(previewCoordinates = preview)
        assertThat(partitionDraftLines(withPreview).preview).containsExactly(north, heldAt).inOrder()

        val singlePoint = withPreview.copy(previewCoordinates = listOf(north))
        assertThat(partitionDraftLines(singlePoint).preview).isEmpty()

        val dragging = withPreview.copy(draggedPinIndex = 1, draggedCoordinate = heldAt)
        assertThat(partitionDraftLines(dragging).preview).isEmpty()
    }
}
