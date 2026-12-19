package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.core.graphics.createBitmap
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import app.openhikes.core.testing.android.FakeTrailMapPictureRenderer
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import java.io.ByteArrayOutputStream
import java.io.File

// The hike, walk, and fakes the share card ViewModel's tests build it from.

internal fun seedWalkShareRepository(
    hikeId: HikeId,
    walkId: String,
    photos: List<HikePhoto> = emptyList(),
    walkStart: Long = 1_800_000_000_000L,
    routeRevisionOverride: String? = null,
    endReason: TrailWalkEndReason = TrailWalkEndReason.REACHED_END,
    route: List<RouteCoordinate> = sampleRoute()
): FakeHikeRepository {
    val distance = RouteGeometry.routeLengthMeters(route)
    val hike = Hike(
        id = hikeId,
        title = "Ridge Loop",
        distanceMeters = distance,
        dateEpochMillis = walkStart,
        route = route,
        photos = photos
    )
    val walk = HikeWalk(
        id = walkId,
        hikeId = hikeId,
        startedAtEpochMillis = walkStart,
        endedAtEpochMillis = walkStart + 3_600_000L,
        distanceMeters = distance / 2.0,
        durationSeconds = 1_800.0,
        coveredIntervals = listOf(0.0, distance / 2.0),
        furthestDistanceMeters = distance / 2.0,
        routeDistanceMeters = distance,
        endReason = endReason,
        routeRevision = routeRevisionOverride ?: TrailWalkRecord.routeRevision(route)
    )
    return FakeHikeRepository(listOf(hike)).apply { seedWalkForTest(walk) }
}

internal fun MainDispatcherRule.createWalkShareViewModel(
    hikeId: HikeId,
    walkId: String,
    repo: FakeHikeRepository,
    settingsRepo: FakeUserSettingsRepository,
    exporter: WalkShareCardExporter,
    photoReader: WalkSharePhotoReader = WalkSharePhotoReader { _, _ -> null },
    mapRenderer: FakeTrailMapPictureRenderer = FakeTrailMapPictureRenderer(),
    proEntitlementRepository: FakeProEntitlementRepository = FakeProEntitlementRepository(),
    mapProviderKeys: MapProviderKeys = MapProviderKeys.Empty
): WalkShareViewModel = WalkShareViewModel(
    rawHikeId = hikeId.value,
    walkId = walkId,
    hikeRepository = repo,
    userSettingsRepository = settingsRepo,
    proEntitlementRepository = proEntitlementRepository,
    mapProviderKeys = mapProviderKeys,
    cardExporter = exporter,
    photoReader = photoReader,
    mapPictureRenderer = mapRenderer,
    defaultDispatcher = testDispatcher
)

internal fun sampleRoute(): List<RouteCoordinate> = (0..6).map { index ->
    RouteCoordinate(
        latitude = 47.7180 + index * 0.001,
        longitude = 12.8300 + index * 0.001,
        elevationMeters = 520.0 + index * 20.0,
        timestampEpochMillis = index * 300_000L
    )
}

internal fun sampleJpegBytes(): ByteArray {
    val bitmap = createBitmap(400, 300, Bitmap.Config.ARGB_8888)
    Canvas(bitmap).drawColor(Color.rgb(40, 120, 90))
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
    bitmap.recycle()
    return out.toByteArray()
}

internal class FakeWalkShareExporter : WalkShareCardExporter {
    var nextFailure: Throwable? = null
    var lastRequest: WalkShareExportRequest? = null

    override suspend fun export(request: WalkShareExportRequest): Result<PreparedSharePhoto> {
        lastRequest = request
        nextFailure?.let {
            nextFailure = null
            return Result.failure(it)
        }
        return Result.success(
            PreparedSharePhoto(
                file = File("/tmp/walk-share.jpeg"),
                displayName = "${request.figures.title}-2027-01-15.jpeg",
                mimeType = "image/jpeg"
            )
        )
    }
}
