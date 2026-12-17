package app.openhikes.feature.trailmaker

import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.testing.FakeTrailPointSource

/** A launch that cannot search for places, for view model tests about everything else. */
internal fun dormantPlaceSources(): TrailMakerPlaceSources = TrailMakerPlaceSources(
    trailPointSource = FakeTrailPointSource(isAvailable = false),
    overlayState = TrailPlacesOverlayState(),
    cameraTracker = MapCameraTracker()
)
