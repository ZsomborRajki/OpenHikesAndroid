package app.openhikes.feature.community

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.CuratedTrail
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeLandings
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.TestScope

internal fun MainDispatcherRule.previewHarness(
    hikeRepo: FakeHikeRepository = FakeHikeRepository(),
    curatedTrailSource: FakeCuratedTrailSource? = null,
    communityOverlayState: CommunityOverlayState = CommunityOverlayState(),
    beforePreview: TestScope.(CommunitySessionStore, CuratedTrail) -> Unit = { _, _ -> },
    landings: FakeHikeLandings = FakeHikeLandings(),
    saverScope: CoroutineScope = CoroutineScope(SupervisorJob() + testDispatcher),
    trailSaver: CommunityTrailSaver = CommunityTrailSaver(hikeRepo, landings, saverScope),
    configureCommons: FakeCommonsPhotoSource.() -> Unit = {}
): PreviewTestHarness {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val trail = CommunityTestFixtures.almbachklammTrail()
    val curatedSource = curatedTrailSource ?: FakeCuratedTrailSource(
        trailsOutcome = CuratedTrailOutcome.Trails(listOf(trail)),
        byRelationId = mapOf(trail.relationId to trail)
    )
    val commonsSource = FakeCommonsPhotoSource(trailPhotos = samplePhotosOnDisk()).apply(configureCommons)
    val highlightState = RouteHighlightState()
    val photosOverlayState = TrailPhotosOverlayState()
    val sessionScope = TestScope(testDispatcher)
    val sessionStore = createSessionStore(
        context = context,
        trail = trail,
        curatedSource = curatedSource,
        commonsSource = commonsSource,
        communityOverlayState = communityOverlayState,
        sessionScope = sessionScope
    )
    sessionScope.beforePreview(sessionStore, trail)
    val stagingManager = CommunityStagingManager(context, testDispatcher)
    val viewModel = CommunityTrailPreviewViewModel(
        listingId = trail.listingId,
        context = context,
        sessionStore = sessionStore,
        curatedTrailSource = curatedSource,
        commonsPhotoSource = commonsSource,
        stagingManager = stagingManager,
        hikeRepository = hikeRepo,
        userSettingsRepository = FakeUserSettingsRepository(),
        routeElevationSource = FakeRouteElevationSource(cannedHeights = listOf(560.0, 620.0, 710.0, 640.0, 565.0)),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = highlightState,
        trailPhotosOverlayState = photosOverlayState,
        trailSaver = trailSaver,
        applicationScope = CoroutineScope(SupervisorJob() + testDispatcher),
        defaultDispatcher = testDispatcher,
        ioDispatcher = testDispatcher
    )
    return PreviewTestHarness(
        trail,
        curatedSource,
        hikeRepo,
        highlightState,
        photosOverlayState,
        sessionScope,
        sessionStore,
        stagingManager,
        landings,
        saverScope,
        trailSaver,
        viewModel
    )
}

private fun MainDispatcherRule.createSessionStore(
    context: Context,
    trail: CuratedTrail,
    curatedSource: FakeCuratedTrailSource,
    commonsSource: FakeCommonsPhotoSource,
    communityOverlayState: CommunityOverlayState,
    sessionScope: TestScope
): CommunitySessionStore = CommunitySessionStore(
    context = context,
    curatedTrailSource = curatedSource,
    commonsPhotoSource = commonsSource,
    stopPlaceSearchSource = emptyStopPlaceSearchSource(),
    stagingManager = CommunityStagingManager(context, testDispatcher),
    mapCameraTracker = MapCameraTracker().apply {
        update(MapCameraState(center = trail.pinCoordinate, zoom = 12.5))
    },
    communityOverlayState = communityOverlayState,
    applicationScope = sessionScope.backgroundScope,
    defaultDispatcher = testDispatcher
)

internal data class PreviewTestHarness(
    val trail: CuratedTrail,
    val curatedSource: FakeCuratedTrailSource,
    val hikeRepo: FakeHikeRepository,
    val highlightState: RouteHighlightState,
    val photosOverlayState: TrailPhotosOverlayState,
    val sessionScope: TestScope,
    val sessionStore: CommunitySessionStore,
    val stagingManager: CommunityStagingManager,
    val landings: FakeHikeLandings,
    val saverScope: CoroutineScope,
    val trailSaver: CommunityTrailSaver,
    val viewModel: CommunityTrailPreviewViewModel
) {
    /** Where this visit's photos were staged. */
    fun stagedPhotoFolder(): File =
        checkNotNull(File(sessionStore.photosForOwner(trail.listingId).first().localFilePath!!).parentFile)

    /** Back, Close, a new search or another trail: the preview leaves the back stack. */
    fun leavePreview() = ViewModelStore().apply { put("preview", viewModel) }.clear()
}

private fun samplePhotosOnDisk(): List<CommonsTrailPhoto> {
    val stagedPhoto = File.createTempFile("commons-preview-test-", ".jpg").apply {
        writeBytes(CommunityTestFixtures.TINY_JPEG_BYTES)
        deleteOnExit()
    }
    return CommunityTestFixtures.sampleCommonsPhotos(localFilePath = stagedPhoto.absolutePath)
}

private fun emptyStopPlaceSearchSource(): StopPlaceSearchSource = object : StopPlaceSearchSource {
    override suspend fun search(query: String, biasRegion: CommunityMapRegion?): TrailStopSearchAnswer =
        TrailStopSearchAnswer.Failed(MapSearchFailureReason.NO_RESULTS)

    override suspend fun reverseName(coordinate: GeoCoordinate): String? = null
    override suspend fun reverseAddress(coordinate: GeoCoordinate): String? = null
}
