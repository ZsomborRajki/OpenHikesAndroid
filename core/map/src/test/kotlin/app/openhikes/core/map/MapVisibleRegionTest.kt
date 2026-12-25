package app.openhikes.core.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.CommunityQueryPolicy
import app.openhikes.core.model.CuratedTrailQuery
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailPointQuery
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

class MapVisibleRegionTest {
    @Test
    fun anOrdinaryPanNeedsOnlyThreeProjectionsAndMatchesTheFullSearchFootprint() {
        val padding = PaddingValues(start = 90.dp, top = 72.dp, bottom = 300.dp)
        val camera = MapCameraState(center = GeoCoordinate(47.62, 179.995), zoom = 11.0)
        var calls = 0
        fun region(flatZoom: Double?) = projectVisibleRegion(
            viewportWidth = 411.dp,
            viewportHeight = 891.dp,
            usablePadding = padding,
            layoutDirection = LayoutDirection.Rtl,
            flatNorthUpZoom = flatZoom
        ) { point ->
            calls++
            projectCameraScreenPoint(camera, 411.dp, 891.dp, point)
        }

        val fast = requireNotNull(region(camera.zoom))
        assertThat(calls).isEqualTo(3)
        assertThat(fast.bounds.westLon).isGreaterThan(fast.bounds.eastLon)
        val sampled = requireNotNull(region(null))
        assertThat(fast.center).isEqualTo(sampled.center)
        assertThat(fast.bounds.southLat).isEqualTo(sampled.bounds.southLat)
        assertThat(fast.bounds.northLat).isEqualTo(sampled.bounds.northLat)
        assertThat(fast.bounds.westLon).isWithin(1e-9).of(sampled.bounds.westLon)
        assertThat(fast.bounds.eastLon).isWithin(1e-9).of(sampled.bounds.eastLon)
        assertThat(fast.longitudeDelta).isWithin(1e-9).of(sampled.longitudeDelta)
    }

    @Test
    fun aMissingOrInvertedCornerDuringCameraMotionLeavesNoUsableRegion() {
        fun region(bottom: GeoCoordinate?) =
            projectVisibleRegion(411.dp, 891.dp, PaddingValues(0.dp), LayoutDirection.Ltr, flatNorthUpZoom = 11.0) {
                if (it.y == 891.dp) bottom else GeoCoordinate(47.0, 12.0)
            }

        assertThat(region(null)).isNull()
        assertThat(region(GeoCoordinate(48.0, 13.0))).isNull()
    }

    @Test
    fun compactAndSidePanelGeometriesAtSameZoomYieldDistinctBoundsAndEligibility() = runTest {
        val camera = MapCameraState(center = GeoCoordinate(47.62, 12.97), zoom = 10.6)
        // Compact portrait with a half-height bottom sheet leaves a smaller unobstructed map.
        val compact = projectCameraVisibleRegion(
            camera = camera,
            viewportWidth = 411.dp,
            viewportHeight = 891.dp,
            usablePadding = PaddingValues(top = 80.dp, bottom = 450.dp),
            layoutDirection = LayoutDirection.Ltr
        )!!
        // Wide tablet with a docked side panel leaves a much larger unobstructed map at the same zoom.
        val sidePanel = projectCameraVisibleRegion(
            camera = camera,
            viewportWidth = 1_280.dp,
            viewportHeight = 800.dp,
            usablePadding = PaddingValues(start = 360.dp, top = 24.dp, bottom = 24.dp),
            layoutDirection = LayoutDirection.Ltr
        )!!

        val tracker = MapCameraTracker().apply { update(camera) }

        tracker.updateVisibleRegion(compact)
        assertThat(tracker.canSearchVisibleArea.first()).isTrue()
        val compactArea = tracker.currentSearchableArea()
        assertThat(compactArea).isNotNull()
        assertThat(compactArea?.bounds).isEqualTo(compact.bounds)

        tracker.updateVisibleRegion(sidePanel)
        assertThat(tracker.canSearchVisibleArea.first()).isFalse()
        assertThat(tracker.currentSearchableArea()).isNull()
        // Community's wider 100 km ceiling still allows the side-panel viewport at this zoom.
        assertThat(tracker.canSearchCommunityArea.first()).isTrue()
        assertThat(tracker.currentCommunityRegion().longitudeDelta).isGreaterThan(compact.longitudeDelta)
    }

    @Test
    fun sheetDetentsAndSidePanelDirectionShiftUnobstructedCenterAndBounds() {
        val camera = MapCameraState(center = GeoCoordinate(47.62, 12.97), zoom = 14.0)
        val peek = projectCameraVisibleRegion(
            camera = camera,
            viewportWidth = 411.dp,
            viewportHeight = 891.dp,
            usablePadding = PaddingValues(top = 80.dp, bottom = 140.dp),
            layoutDirection = LayoutDirection.Ltr
        )!!
        val half = projectCameraVisibleRegion(
            camera = camera,
            viewportWidth = 411.dp,
            viewportHeight = 891.dp,
            usablePadding = PaddingValues(top = 80.dp, bottom = 460.dp),
            layoutDirection = LayoutDirection.Ltr
        )!!
        assertThat(half.latitudeDelta).isLessThan(peek.latitudeDelta)
        assertThat(half.center.latitude).isGreaterThan(peek.center.latitude)

        val ltrPanel = projectCameraVisibleRegion(
            camera = camera,
            viewportWidth = 960.dp,
            viewportHeight = 600.dp,
            usablePadding = PaddingValues(start = 360.dp),
            layoutDirection = LayoutDirection.Ltr
        )!!
        val rtlPanel = projectCameraVisibleRegion(
            camera = camera,
            viewportWidth = 960.dp,
            viewportHeight = 600.dp,
            usablePadding = PaddingValues(start = 360.dp),
            layoutDirection = LayoutDirection.Rtl
        )!!
        assertThat(ltrPanel.center.longitude).isGreaterThan(camera.center.longitude)
        assertThat(rtlPanel.center.longitude).isLessThan(camera.center.longitude)
    }

    @Test
    fun rotationAndTiltChangeVisibleRegionAndCommunitySpan() {
        val flat = MapCameraState(center = GeoCoordinate(47.62, 12.97), zoom = 14.0, bearing = 0.0, pitch = 0.0)
        val rotated = flat.copy(bearing = 90.0)
        val tilted = flat.copy(pitch = 50.0)

        val flatRegion = projectCameraVisibleRegion(flat, 411.dp, 891.dp, PaddingValues(0.dp), LayoutDirection.Ltr)!!
        val rotatedRegion = projectCameraVisibleRegion(
            rotated,
            411.dp,
            891.dp,
            PaddingValues(0.dp),
            LayoutDirection.Ltr
        )!!
        val tiltedRegion = projectCameraVisibleRegion(
            tilted,
            411.dp,
            891.dp,
            PaddingValues(0.dp),
            LayoutDirection.Ltr
        )!!

        // On a portrait viewport, rotating 90 degrees swaps the long axis from north-south to east-west.
        assertThat(rotatedRegion.longitudeDelta).isGreaterThan(flatRegion.longitudeDelta)
        assertThat(rotatedRegion.latitudeDelta).isLessThan(flatRegion.latitudeDelta)
        // Pitching 50 degrees stretches the visible horizon away from the flat north-up span.
        assertThat(tiltedRegion.latitudeDelta).isGreaterThan(flatRegion.latitudeDelta)

        val tracker = MapCameraTracker()
        tracker.update(flat)
        tracker.updateVisibleRegion(flatRegion)
        val flatCommunity = tracker.currentCommunityRegion()

        tracker.update(rotated)
        tracker.updateVisibleRegion(rotatedRegion)
        val rotatedCommunity = tracker.currentCommunityRegion()
        assertThat(rotatedCommunity).isNotEqualTo(flatCommunity)
    }

    @Test
    fun dateLineWrappingPreservesCompactLongitudeSpanAndSplitsSearchBoxes() {
        val camera = MapCameraState(center = GeoCoordinate(0.0, 179.995), zoom = 14.0)
        val region = projectCameraVisibleRegion(camera, 411.dp, 891.dp, PaddingValues(0.dp), LayoutDirection.Ltr)!!

        assertThat(region.bounds.westLon).isGreaterThan(region.bounds.eastLon)
        assertThat(region.longitudeDelta).isLessThan(1.0)

        val tracker = MapCameraTracker().apply {
            update(camera)
            updateVisibleRegion(region)
        }
        val area = tracker.currentSearchableArea()!!
        val boxes = TrailPointQuery.searchBoxes(area)
        assertThat(boxes).hasSize(2)
        assertThat(boxes.any { it.west > 179.0 && it.east <= 180.0 }).isTrue()
        assertThat(boxes.any { it.west >= -180.0 && it.east < -179.0 }).isTrue()
    }

    @Test
    fun anExpandedSheetLeavesTheSearchLessMapThanTheHalfSheetItIsFramedAs() {
        val camera = MapCameraState(center = GeoCoordinate(47.62, 12.97), zoom = 14.0)
        val viewport = PaddingValues(top = 80.dp, bottom = 140.dp)
        // Camera framing counts the expanded sheet as half height, so both detents share this.
        val focus = PaddingValues(bottom = 300.dp)
        fun searched(sheetTop: Dp?) = projectCameraVisibleRegion(
            camera = camera,
            viewportWidth = 411.dp,
            viewportHeight = 891.dp,
            usablePadding = visibleSearchPadding(viewport, focus, LayoutDirection.Ltr, 891.dp, sheetTop),
            layoutDirection = LayoutDirection.Ltr
        )!!

        val half = searched(sheetTop = 451.dp)
        val expanded = searched(sheetTop = 200.dp)
        assertThat(expanded.bounds.southLat).isGreaterThan(half.bounds.southLat)
        assertThat(expanded.latitudeDelta).isLessThan(half.latitudeDelta)
        // A sheet lowered below the peek inset never gives back the map the viewport leaves out.
        assertThat(searched(sheetTop = 880.dp)).isEqualTo(
            projectCameraVisibleRegion(camera, 411.dp, 891.dp, viewport, LayoutDirection.Ltr)
        )
        // With no sheet measured, the camera's framing inset stands in for it.
        assertThat(searched(sheetTop = null)).isEqualTo(
            projectCameraVisibleRegion(
                camera,
                411.dp,
                891.dp,
                PaddingValues(top = 80.dp, bottom = 440.dp),
                LayoutDirection.Ltr
            )
        )
    }

    @Test
    fun aViewShowingSeveralWorldCopiesReadsAsTheWholeWorld() {
        // At zoom 1 a 2,048 dp map shows two worlds side by side: its center and side midpoints
        // all project to the same longitude.
        val camera = MapCameraState(center = GeoCoordinate(10.0, 20.0), zoom = 1.0)
        val region = projectCameraVisibleRegion(camera, 2_048.dp, 800.dp, PaddingValues(0.dp), LayoutDirection.Ltr)!!

        assertThat(region.longitudeDelta).isEqualTo(360.0)
        assertThat(region.bounds.westLon).isEqualTo(-180.0)
        assertThat(region.bounds.eastLon).isEqualTo(180.0)
        val tracker = MapCameraTracker().apply {
            update(camera)
            updateVisibleRegion(region)
        }
        assertThat(tracker.currentSearchableArea()).isNull()
        assertThat(CommunityQueryPolicy.searchArea(tracker.currentCommunityRegion())).isNull()

        // Less than one world across still reads its real span.
        val narrower = projectCameraVisibleRegion(camera, 600.dp, 800.dp, PaddingValues(0.dp), LayoutDirection.Ltr)!!
        assertThat(narrower.longitudeDelta).isWithin(1.0).of(600.0 / 1_024.0 * 360.0)
    }

    @Test
    fun aTiltedViewAsksCommunityForTheGroundItShowsAndTitleSearchStaysCircular() {
        val camera = MapCameraState(center = GeoCoordinate(47.62, 12.97), zoom = 12.0, pitch = 50.0)
        val region = projectCameraVisibleRegion(camera, 411.dp, 891.dp, PaddingValues(0.dp), LayoutDirection.Ltr)!!
        val northReach = region.bounds.northLat - region.center.latitude
        val southReach = region.center.latitude - region.bounds.southLat
        assertThat(northReach).isGreaterThan(southReach * 1.5)

        val tracker = MapCameraTracker().apply {
            update(camera)
            updateVisibleRegion(region)
        }
        val area = CommunityQueryPolicy.searchArea(tracker.currentCommunityRegion())!!
        val box = CuratedTrailQuery.searchBoxes(area).single()
        assertThat(box.north).isWithin(1e-9).of(region.bounds.northLat)
        assertThat(box.south).isWithin(1e-9).of(region.bounds.southLat)
        assertThat(box.west).isWithin(1e-9).of(region.bounds.westLon)
        assertThat(box.east).isWithin(1e-9).of(region.bounds.eastLon)

        val title = tracker.currentTitleSearchArea()!!
        assertThat(title.bounds).isNull()
        assertThat(title.visibleSpan).isNull()
    }

    @Test
    fun unavailableProjectionFallsBackWithExplicitBoundsAndPreservesTitleSearchRadius() {
        val unavailable = projectVisibleRegion(
            viewportWidth = 411.dp,
            viewportHeight = 891.dp,
            usablePadding = PaddingValues(0.dp),
            layoutDirection = LayoutDirection.Ltr,
            screenToCoordinate = { null }
        )
        assertThat(unavailable).isNull()

        val camera = MapCameraState(center = GeoCoordinate(47.62, 12.97), zoom = 14.0)
        val tracker = MapCameraTracker().apply {
            update(camera)
            updateVisibleRegion(null)
        }
        val fallbackArea = tracker.currentSearchableArea()
        assertThat(fallbackArea).isNotNull()
        assertThat(fallbackArea?.bounds).isNotNull()

        // Title search keeps its 25-50 km circular radius and no visible span, centered on the visible region.
        val shiftedRegion = projectCameraVisibleRegion(
            camera = camera,
            viewportWidth = 411.dp,
            viewportHeight = 891.dp,
            usablePadding = PaddingValues(top = 60.dp, bottom = 420.dp),
            layoutDirection = LayoutDirection.Ltr
        )!!
        tracker.updateVisibleRegion(shiftedRegion)
        val titleArea = tracker.currentTitleSearchArea()!!
        assertThat(titleArea.visibleSpan).isNull()
        assertThat(titleArea.radiusMeters).isAtLeast(CommunityQueryPolicy.TITLE_SEARCH_MIN_RADIUS_METERS)
        assertThat(titleArea.radiusMeters).isAtMost(CommunityQueryPolicy.TITLE_SEARCH_MAX_RADIUS_METERS)
        assertThat(abs(titleArea.center.latitude - shiftedRegion.center.latitude)).isLessThan(1e-6)
    }
}
