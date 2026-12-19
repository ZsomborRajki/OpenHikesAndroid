package app.openhikes.core.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.CommunityQueryPolicy
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailPointQuery
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

class MapVisibleRegionTest {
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
