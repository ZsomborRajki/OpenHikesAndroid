package app.openhikes.feature.trailmaker

import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailDraftRefusal
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailStopTrail
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailLegRouter
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeStopPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailDraftRepository
import app.openhikes.core.testing.android.FakeTrailGraphCoverage
import app.openhikes.core.testing.android.FakeTrailStopGround
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Trail Maker names the stops nobody named from the app's own map data and measures every stop, and
 * the row, the numbered pin, and the card say the same thing about it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerStopNamingViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val hut = GeoCoordinate(47.7225, 12.8301)
    private val shore = GeoCoordinate(47.7184, 12.8318)
    private val pass = GeoCoordinate(47.7260, 12.8270)

    private val draftRepository = FakeTrailDraftRepository()
    private val settings = FakeUserSettingsRepository()
    private val geocoder = FakeStopPlaceSearchSource()
    private val overlayState = TrailDraftOverlayState()
    private lateinit var savedLocale: Locale

    @Before
    fun pinLocale() {
        savedLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    @After
    fun restoreLocale() {
        Locale.setDefault(savedLocale)
    }

    @Test
    fun aHutNamesItsStopAndEveryStopCarriesItsHeightOnRowPinAndCard() = runTest(testDispatcher) {
        val ground = FakeTrailStopGround(
            isAvailable = true,
            placeNameProvider = { if (it == hut) "Lakeshore Hut" else null },
            heightProvider = { heightOf(it) }
        )
        val vm = createViewModel(ground)
        advanceUntilIdle()
        dropStop(hut)
        dropStop(pass)
        dropStop(shore)
        advanceUntilIdle()

        val rows = vm.uiState.value.rows
        assertThat(rows.map { it.name }).containsExactly("Lakeshore Hut", "", "").inOrder()
        assertThat(rows.map { it.heightMeters }).containsExactly(880.0, 912.0, 700.0).inOrder()
        assertThat(overlayState.overlay.value?.pins?.map { it.label }).containsExactly(
            "Lakeshore Hut, Start, 880 meters",
            "Point at 912 m, Stop 1",
            "Destination, 700 meters"
        ).inOrder()
        assertThat(geocoder.reverseNamesAsked).containsExactly(pass, shore).inOrder()
        assertThat(draftRepository.currentStoredDraft.waypoints.map { it.heightMeters })
            .containsExactly(880.0, 912.0, 700.0)
            .inOrder()

        overlayState.interactionHandler?.onTapStopPin(requireNotNull(rows[1].waypointId))
        val card = requireNotNull(vm.uiState.value.placeCard)
        assertThat(card.nameForStop).isEmpty()
        assertThat(card.heightMeters).isEqualTo(912.0)

        settings.changeRegionalUnits(RegionalUnits(distance = DistanceUnit.IMPERIAL))
        advanceUntilIdle()
        assertThat(overlayState.overlay.value?.pins?.get(1)?.label).isEqualTo("Point at 2,992 ft, Stop 1")
    }

    @Test
    fun anAnswerLandingAfterTheStopWasDraggedIsRefusedAndTheNewSpotIsAsked() = runTest(testDispatcher) {
        val hutAnswer = CompletableDeferred<Unit>()
        val ground = FakeTrailStopGround(
            isAvailable = true,
            placeNameProvider = {
                if (it == hut) {
                    hutAnswer.await()
                    "Lakeshore Hut"
                } else {
                    null
                }
            },
            heightProvider = { heightOf(it) }
        )
        val vm = createViewModel(ground)
        advanceUntilIdle()
        dropStop(shore)
        dropStop(hut)
        advanceUntilIdle()

        val handler = requireNotNull(overlayState.interactionHandler)
        assertThat(handler.onBeginPinDrag(1)).isTrue()
        handler.onMovePinDrag(pass)
        handler.onEndPinDrag()
        hutAnswer.complete(Unit)
        advanceUntilIdle()

        val moved = vm.uiState.value.rows[1]
        assertThat(moved.name).isEmpty()
        assertThat(moved.heightMeters).isEqualTo(912.0)
        assertThat(ground.placeNamesAsked).containsExactly(shore, hut, pass).inOrder()
        assertThat(draftRepository.currentStoredDraft.waypoints.map { it.name }).doesNotContain("Lakeshore Hut")
    }

    @Test
    fun anAnswerLandingAfterTheStopWasDeletedIsDropped() = runTest(testDispatcher) {
        val hutAnswer = CompletableDeferred<Unit>()
        val ground = FakeTrailStopGround(
            isAvailable = true,
            placeNameProvider = {
                hutAnswer.await()
                "Lakeshore Hut"
            },
            heightProvider = { heightOf(it) }
        )
        val vm = createViewModel(ground)
        advanceUntilIdle()
        dropStop(hut)
        advanceUntilIdle()

        vm.onAction(TrailMakerAction.DeleteStop(requireNotNull(vm.uiState.value.rows.first { !it.isOpen }.waypointId)))
        hutAnswer.complete(Unit)
        advanceUntilIdle()

        assertThat(vm.uiState.value.rows.all { it.isOpen }).isTrue()
        assertThat(draftRepository.currentStoredDraft.waypoints).isEmpty()
        assertThat(overlayState.overlay.value?.pins).isEmpty()
    }

    @Test
    fun aNewlyRoutedLegBringsTheGraphThatNamesTheStartByItsPath() = runTest(testDispatcher) {
        var graphArrived = false
        val router = FakeTrailLegRouter(
            handler = { ends, _ ->
                graphArrived = true
                TrailLegRoute.straight(ends, TrailLegSnap.Snapped)
            }
        )
        val ground = FakeTrailStopGround(
            isAvailable = true,
            trailProvider = {
                if (graphArrived) TrailStopTrail.Named("Thumsee Shore Path") else TrailStopTrail.Unread
            }
        )
        val vm = createViewModel(ground, router)
        advanceUntilIdle()
        dropStop(shore)
        advanceUntilIdle()
        assertThat(vm.uiState.value.rows.first { !it.isOpen }.name).isEmpty()

        dropStop(hut)
        advanceUntilIdle()

        assertThat(vm.uiState.value.rows.map { it.name }).containsExactly("Thumsee Shore Path", "Thumsee Shore Path")
        assertThat(overlayState.overlay.value?.pins?.first()?.label).isEqualTo("Thumsee Shore Path, Start")
    }

    @Test
    fun anAnswerLandingAfterTheStopsWereReorderedNamesTheStopItWasAskedAbout() = runTest(testDispatcher) {
        val hutAnswer = CompletableDeferred<Unit>()
        val ground = FakeTrailStopGround(
            isAvailable = true,
            placeNameProvider = {
                if (it == hut) {
                    hutAnswer.await()
                    "Lakeshore Hut"
                } else {
                    null
                }
            },
            heightProvider = { heightOf(it) }
        )
        val vm = createViewModel(ground)
        advanceUntilIdle()
        dropStop(hut)
        dropStop(shore)
        advanceUntilIdle()

        val hutId = requireNotNull(vm.uiState.value.rows.first { !it.isOpen }.waypointId)
        vm.onAction(TrailMakerAction.MoveStop(hutId, delta = 1))
        hutAnswer.complete(Unit)
        advanceUntilIdle()

        val rows = vm.uiState.value.rows
        assertThat(rows.map { it.waypointId }.last()).isEqualTo(hutId)
        assertThat(rows.map { it.name }).containsExactly("", "Lakeshore Hut").inOrder()
        assertThat(rows.map { it.heightMeters }).containsExactly(700.0, 880.0).inOrder()
        assertThat(overlayState.overlay.value?.pins?.map { it.label })
            .containsExactly("Start, 700 meters", "Lakeshore Hut, Destination, 880 meters")
            .inOrder()
    }

    @Test
    fun aTrailPlannedToAnUnnamedSpotIsNamedByTheHutStandingThere() = runTest(testDispatcher) {
        overlayState.requestPlanDestination(coordinate = hut)
        val ground = FakeTrailStopGround(
            isAvailable = true,
            placeNameProvider = { if (it == hut) "Lakeshore Hut" else null },
            heightProvider = { heightOf(it) }
        )
        val vm = createViewModel(ground)
        advanceUntilIdle()

        val planned = vm.uiState.value.rows.single { !it.isOpen }
        assertThat(planned.name).isEqualTo("Lakeshore Hut")
        assertThat(planned.heightMeters).isEqualTo(880.0)
        assertThat(geocoder.reverseNamesAsked).isEmpty()
    }

    @Test
    fun theAppLanguageChangingWhileTheDrawingIsOpenWordsThePinsAgain() = runTest(testDispatcher) {
        val words = SwitchableWords()
        val ground = FakeTrailStopGround(isAvailable = true, heightProvider = { heightOf(it) })
        val vm = createViewModel(ground, words = words)
        vm.onLanguageShown("en-US")
        advanceUntilIdle()
        dropStop(pass)
        advanceUntilIdle()
        assertThat(overlayState.overlay.value?.pins?.single()?.label).isEqualTo("Start, 912 meters")

        // The screen comes back in German around the same view model; the rows follow by themselves.
        words.german = true
        vm.onLanguageShown("en-US")
        assertThat(overlayState.overlay.value?.pins?.single()?.label).isEqualTo("Start, 912 meters")
        vm.onLanguageShown("de-DE")

        assertThat(overlayState.overlay.value?.pins?.single()?.label).isEqualTo("Startpunkt, 912 meters")
    }

    @Test
    fun aNameThatArrivesWhileASaveWaitsIsOnTheStopOnceTheSaveStopped() = runTest(testDispatcher) {
        val answers = LateAnswers()
        val path = CompletableDeferred<Unit>()
        val router = FakeTrailLegRouter(
            handler = { ends, _ ->
                path.await()
                TrailLegRoute.straight(ends, TrailLegSnap.Refused(TrailLegOutage.OFFLINE))
            }
        )
        val vm = openTwoStops(answers.ground, router)
        save(vm)
        assertThat(vm.uiState.value.isSaving).isTrue()

        answers.give()
        runCurrent()
        path.complete(Unit)
        advanceUntilIdle()

        assertThat(vm.uiState.value.savePathWarning).isNotNull()
        assertHutIsNamedAndAskedAboutOnce(vm, answers.ground)
    }

    @Test
    fun aNameThatArrivesDuringASaveThatIsRefusedIsOnTheStopAfterIt() = runTest(testDispatcher) {
        val answers = LateAnswers()
        val written = CompletableDeferred<Unit>()
        val refusing = object : HikeRepository by FakeHikeRepository() {
            override suspend fun saveDrawnTrail(
                title: String,
                distanceMeters: Double,
                route: List<RouteCoordinate>,
                madeOnEpochMillis: Long,
                places: List<TrailPoint>,
                commonsPhotos: List<CommonsTrailPhoto>,
                hikeId: HikeId
            ): Result<Hike> {
                written.await()
                return Result.failure(IOException("Disk full"))
            }
        }
        val vm = openTwoStops(answers.ground, hikes = refusing)
        save(vm)
        assertThat(vm.uiState.value.isSaving).isTrue()

        answers.give()
        runCurrent()
        written.complete(Unit)
        advanceUntilIdle()

        assertThat(vm.uiState.value.refusal).isEqualTo(TrailDraftRefusal.NOT_SAVED)
        assertHutIsNamedAndAskedAboutOnce(vm, answers.ground)
    }

    @Test
    fun aNameThatArrivesWhileASaveWaitsIsKeptWithADrawingTheSaveCouldNotClear() = runTest(testDispatcher) {
        val answers = LateAnswers()
        val path = CompletableDeferred<Unit>()
        val router = FakeTrailLegRouter(
            handler = { ends, _ ->
                path.await()
                TrailLegRoute.straight(ends, TrailLegSnap.Snapped)
            }
        )
        val refusing = object : TrailDraftRepository by draftRepository {
            override suspend fun clearDraft(): Result<Unit> = Result.failure(IOException("Disk full"))
        }
        val vm = openTwoStops(answers.ground, router, drafts = refusing)
        save(vm)
        assertThat(vm.uiState.value.isSaving).isTrue()

        answers.give()
        runCurrent()
        path.complete(Unit)
        advanceUntilIdle()

        assertThat(vm.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)
        assertHutIsNamedAndAskedAboutOnce(vm, answers.ground)
        assertThat(draftRepository.currentStoredDraft.waypoints.map { it.name })
            .containsExactly("Lakeshore Hut", "")
            .inOrder()
    }

    @Test
    fun aRefusedSaveAsksNothingAgainAndTheLookupItFoundUnderWayStillNamesItsStop() = runTest(testDispatcher) {
        val answers = LateAnswers()
        val hikes = FakeHikeRepository().apply { nextDrawnTrailSaveFailure = IOException("Disk full") }
        val vm = openTwoStops(answers.ground, hikes = hikes)
        save(vm)
        assertThat(vm.uiState.value.refusal).isEqualTo(TrailDraftRefusal.NOT_SAVED)

        answers.give()
        advanceUntilIdle()

        assertHutIsNamedAndAskedAboutOnce(vm, answers.ground)
        hikes.nextDrawnTrailSaveFailure = IOException("Disk full")
        save(vm)
        advanceUntilIdle()
        assertHutIsNamedAndAskedAboutOnce(vm, answers.ground)
        assertThat(geocoder.reverseNamesAsked).containsExactly(shore)
    }

    @Test
    fun aNameThatArrivesDuringACloseThatIsRefusedIsOnTheStopAfterIt() = runTest(testDispatcher) {
        val answers = LateAnswers()
        val written = CompletableDeferred<Unit>()
        val refusing = object : TrailDraftRepository by draftRepository {
            override suspend fun clearDraft(): Result<Unit> {
                written.await()
                return Result.failure(IOException("Disk full"))
            }
        }
        val vm = openTwoStops(answers.ground, drafts = refusing)
        vm.onCloseRequested()
        vm.onDiscardTrail()
        runCurrent()
        assertThat(vm.uiState.value.isClosing).isTrue()

        answers.give()
        runCurrent()
        written.complete(Unit)
        advanceUntilIdle()

        assertThat(vm.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.DISCARD)
        assertHutIsNamedAndAskedAboutOnce(vm, answers.ground)
    }

    @Test
    fun nothingIsLookedUpOnceTheTrailIsSaved() = runTest(testDispatcher) {
        val answers = LateAnswers()
        val vm = openTwoStops(answers.ground)
        save(vm)
        assertThat(vm.uiState.value.savedHikeId).isNotNull()

        answers.give()
        advanceUntilIdle()

        assertThat(answers.ground.placeNamesAsked).containsExactly(hut)
        assertThat(geocoder.reverseNamesAsked).isEmpty()
        assertThat(draftRepository.currentStoredDraft.isEmpty).isTrue()
    }

    /** Knows the hut, and says so only once asked to. */
    private inner class LateAnswers {
        private val answer = CompletableDeferred<Unit>()
        val ground = FakeTrailStopGround(
            isAvailable = true,
            placeNameProvider = {
                answer.await()
                if (it == hut) "Lakeshore Hut" else null
            },
            heightProvider = { heightOf(it) }
        )

        fun give() {
            answer.complete(Unit)
        }
    }

    private fun TestScope.openTwoStops(
        ground: FakeTrailStopGround,
        router: FakeTrailLegRouter = FakeTrailLegRouter(),
        hikes: HikeRepository = FakeHikeRepository(),
        drafts: TrailDraftRepository = draftRepository
    ): TrailMakerViewModel {
        val vm = createViewModel(ground, router, hikes = hikes, drafts = drafts)
        advanceUntilIdle()
        dropStop(hut)
        dropStop(shore)
        runCurrent()
        return vm
    }

    private fun TestScope.save(vm: TrailMakerViewModel) {
        vm.onAction(TrailMakerAction.OpenSaveDialog)
        vm.onConfirmSave()
        runCurrent()
    }

    private fun assertHutIsNamedAndAskedAboutOnce(vm: TrailMakerViewModel, ground: FakeTrailStopGround) {
        val rows = vm.uiState.value.rows
        assertThat(rows.map { it.name }).containsExactly("Lakeshore Hut", "").inOrder()
        assertThat(rows.map { it.heightMeters }).containsExactly(880.0, 700.0).inOrder()
        assertThat(overlayState.overlay.value?.pins?.first()?.label).isEqualTo("Lakeshore Hut, Start, 880 meters")
        assertThat(ground.placeNamesAsked).containsExactly(hut, shore).inOrder()
        assertThat(ground.heightsAsked).containsExactly(hut, shore).inOrder()
    }

    /** English, or a German role word, as the application's resources would say after a change. */
    private class SwitchableWords : TrailStopWords {
        var german = false

        override fun role(role: TrailStopRole): String =
            if (german && role == TrailStopRole.Start) "Startpunkt" else EnglishTrailStopWords.role(role)

        override fun pointAt(elevation: String): String = EnglishTrailStopWords.pointAt(elevation)

        override fun alongRoute(distance: String): String = EnglishTrailStopWords.alongRoute(distance)

        override fun alternativeRoute(spokenTime: String): String = EnglishTrailStopWords.alternativeRoute(spokenTime)

        override fun placeKind(symbol: TrailPlaceSymbol?): String = EnglishTrailStopWords.placeKind(symbol)

        override val photoCredit = EnglishTrailStopWords.photoCredit

        override fun photoCount(count: Int): String = EnglishTrailStopWords.photoCount(count)
    }

    private fun dropStop(coordinate: GeoCoordinate) {
        requireNotNull(overlayState.interactionHandler).onDropPin(coordinate, legEnds = null)
        currentVm?.onAction(TrailMakerAction.AddStopFromPlaceCard)
    }

    private fun heightOf(coordinate: GeoCoordinate): Double = when (coordinate) {
        hut -> 880.0
        pass -> 912.0
        else -> 700.0
    }

    private var currentVm: TrailMakerViewModel? = null

    private fun createViewModel(
        ground: FakeTrailStopGround,
        router: FakeTrailLegRouter = FakeTrailLegRouter(),
        words: TrailStopWords = EnglishTrailStopWords,
        hikes: HikeRepository = FakeHikeRepository(),
        drafts: TrailDraftRepository = draftRepository
    ): TrailMakerViewModel {
        val appScope = CoroutineScope(SupervisorJob() + testDispatcher)
        return TrailMakerViewModel(
            trailDraftRepository = drafts,
            hikeRepository = hikes,
            userSettingsRepository = settings,
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = router,
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            trailGraphCoverage = FakeTrailGraphCoverage(),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = geocoder,
            trailStopGround = ground,
            stopWords = words,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = overlayState,
            draftWriteCoordinator = TrailDraftWriteCoordinator(appScope),
            placeSources = dormantPlaceSources(),
            defaultDispatcher = testDispatcher
        ).also { currentVm = it }
    }
}
