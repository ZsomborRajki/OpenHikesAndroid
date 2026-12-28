package app.openhikes.feature.places

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.FakeWikidataPlaceSource
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import kotlinx.coroutines.CoroutineDispatcher

/** The place every share test opens: an OSM water point by the Thumsee loop. */
internal fun sharedOsmPlace(hikeId: HikeId) = TrailPoint(
    id = "p-osm",
    hikeId = hikeId,
    coordinate = GeoCoordinate(47.7210, 12.8300),
    name = "Thumsee Spring",
    symbol = TrailPlaceSymbol.WATER.rawValue,
    osm = TrailPlaceOsm("node", 123456L)
)

internal fun thumseeLoop(hikeId: HikeId, places: List<TrailPoint> = emptyList()) = Hike(
    id = hikeId,
    title = "Thumsee Loop",
    distanceMeters = 2_000.0,
    dateEpochMillis = 10_000L,
    route = listOf(
        RouteCoordinate(47.71842, 12.831774),
        RouteCoordinate(47.719219, 12.830877),
        RouteCoordinate(47.724008, 12.829098),
        RouteCoordinate(47.71842, 12.831774)
    ),
    places = places
)

internal fun hikePlaceDetailViewModel(
    hikeId: HikeId,
    place: TrailPoint,
    dispatcher: CoroutineDispatcher,
    hikes: HikeRepository = FakeHikeRepository(listOf(thumseeLoop(hikeId, places = listOf(place)))),
    savedState: SavedStateHandle = SavedStateHandle()
) = HikePlaceDetailViewModel(
    rawHikeId = hikeId.value,
    photoPinWords = EnglishPhotoPinWords,
    placeId = place.id,
    hikeRepository = hikes,
    userSettingsRepository = FakeUserSettingsRepository(),
    wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
    mapClaimCoordinator = MapClaimCoordinator(),
    trailPlacesOverlayState = TrailPlacesOverlayState(),
    trailPhotosOverlayState = TrailPhotosOverlayState(),
    photoCaptureController = PhotoCaptureController(),
    defaultDispatcher = dispatcher,
    savedState = savedState
)

internal fun placesAroundViewModel(
    hikeId: HikeId,
    dispatcher: CoroutineDispatcher,
    hikes: HikeRepository = FakeHikeRepository(listOf(thumseeLoop(hikeId))),
    photos: PhotoCaptureController = PhotoCaptureController()
) = PlacesAroundViewModel(
    savedState = SavedStateHandle(),
    rawHikeId = hikeId.value,
    hikeRepository = hikes,
    userSettingsRepository = FakeUserSettingsRepository(),
    trailPointSource = FakeTrailPointSource(),
    wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
    mapClaimCoordinator = MapClaimCoordinator(),
    mapCameraTracker = MapCameraTracker(),
    trailPlacesOverlayState = TrailPlacesOverlayState(),
    photoCaptureController = photos,
    defaultDispatcher = dispatcher
)

internal fun placesNearbyViewModel(
    hikeId: HikeId,
    here: GeoCoordinate,
    hikes: HikeRepository = FakeHikeRepository(
        listOf(Hike(id = hikeId, title = "Morning Walk", distanceMeters = 0.0, dateEpochMillis = 10_000L))
    ),
    photos: PhotoCaptureController = PhotoCaptureController()
) = PlacesNearbyViewModel(
    savedState = SavedStateHandle(),
    rawHikeId = hikeId.value,
    initialLatitude = here.latitude,
    initialLongitude = here.longitude,
    hikeRepository = hikes,
    userSettingsRepository = FakeUserSettingsRepository(),
    recordingController = FakeRecordingController(),
    trailPointSource = FakeTrailPointSource(),
    wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
    mapClaimCoordinator = MapClaimCoordinator(),
    mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = here, zoom = 15.0)) },
    trailPlacesOverlayState = TrailPlacesOverlayState(),
    photoCaptureController = photos
)
