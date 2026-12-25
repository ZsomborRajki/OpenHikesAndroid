package app.openhikes.feature.places

import androidx.lifecycle.ViewModelStore
import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.FakeWikidataPlaceSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Android may end the app while the hiker looks something up for a place they are editing. The place
 * then comes back in edit mode with what was typed, unless that edit was over.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HikePlaceEditRestorationTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val hikes = FakeHikeRepository(listOf(thumseeLoop(HIKE_ID, places = listOf(BOATHOUSE))))
    private val savedState = ScreenSavedState()
    private lateinit var app: App

    @After
    fun tearDown() = app.end()

    @Test
    fun anEditComesBackAsItWasTypedAndIsSaved() = runTest {
        launchApp()
        typeEdit()

        endProcess()

        assertEditIsOpenAsTyped()
        assertThat(stored(BOATHOUSE.id)).isEqualTo(BOATHOUSE)
        app.place.onSaveEdit()
        advanceUntilIdle()
        assertThat(app.isEditing).isFalse()
        assertThat(stored(BOATHOUSE.id).name).isEqualTo("North Boathouse")
        assertThat(stored(BOATHOUSE.id).symbolKind).isEqualTo(TrailPlaceSymbol.VIEWPOINT)
        assertThat(stored(BOATHOUSE.id).note).isEqualTo("Rowing boats.\nClosed in")
    }

    @Test
    fun anEditWithoutANameOrAKindComesBackSo() = runTest {
        launchApp()
        app.place.onStartEdit()
        app.place.onEditNameChange("")
        app.place.onEditSymbolChange(null)

        endProcess()

        assertThat(app.isEditing).isTrue()
        assertThat(app.place.editName.value).isEmpty()
        assertThat(app.place.uiState.value.editSymbol).isNull()
        assertThat(app.place.editNote.value).isEqualTo(BOATHOUSE.note)
    }

    @Test
    fun aNoteTooLongToStoreIsSavedAtTheLengthItWouldBeStored() = runTest {
        val note = "Schön, aber steil. ".repeat(20_000)
        launchApp()
        app.place.onStartEdit()
        app.place.onEditNameChange("Grat ".repeat(20_000))
        app.place.onEditNoteChange(note)

        assertThat(savedState.save()).isLessThan(SAVED_STATE_BYTES)
        restart()

        assertThat(app.isEditing).isTrue()
        assertThat(app.place.editNote.value).isEqualTo(BoundedText.boundedOrEmpty(note, TextBound.NOTES))
    }

    @Test
    fun aNoteThatFitsComesBackAsItWasTypedHoweverManyUnitsItsEmojiTake() = runTest {
        val note = "\uD83C\uDF32".repeat(3_000) + "\n"
        launchApp()
        app.place.onStartEdit()
        app.place.onEditNoteChange(note)

        endProcess()

        assertThat(app.place.editNote.value).isEqualTo(note)
    }

    @Test
    fun aPlaceRemovedMeanwhileDoesNotComeBackInEditMode() = runTest {
        launchApp()
        typeEdit()
        savedState.save()
        hikes.removePlace(HIKE_ID, BOATHOUSE.id)

        restart()

        assertPlaceIsGone()
    }

    @Test
    fun aPlaceOfAHikeDeletedMeanwhileDoesNotComeBackInEditMode() = runTest {
        launchApp()
        typeEdit()
        savedState.save()
        hikes.deleteHike(HIKE_ID)

        restart()

        assertPlaceIsGone()
    }

    @Test
    fun aPlaceChangedMeanwhileKeepsTheOpenEditAndCancelShowsTheChange() = runTest {
        launchApp()
        typeEdit()
        savedState.save()
        hikes.editPlace(HIKE_ID, BOATHOUSE.id, "Old Boathouse", TrailPlaceSymbol.WATER, "From a backup")

        restart()

        assertEditIsOpenAsTyped()
        app.place.onCancelEdit()
        advanceUntilIdle()
        assertThat(app.isEditing).isFalse()
        assertThat(app.place.uiState.value.row?.place?.name).isEqualTo("Old Boathouse")
        app.place.onStartEdit()
        assertThat(app.place.editNote.value).isEqualTo("From a backup")
    }

    @Test
    fun anEditThatWasSavedOrCanceledDoesNotComeBack() = runTest {
        for (end in listOf(HikePlaceDetailViewModel::onSaveEdit, HikePlaceDetailViewModel::onCancelEdit)) {
            launchApp()
            typeEdit()
            end(app.place)
            advanceUntilIdle()
            assertThat(app.isEditing).isFalse()

            endProcess()

            assertThat(app.wasEverEditing).isFalse()
            assertThat(app.place.uiState.value.row).isNotNull()
            app.end()
        }
    }

    @Test
    fun aSaveThatFinishedAfterTheStateWasSavedEndsTheEdit() = runTest {
        launchApp()
        typeEdit()
        app.place.onEditNoteChange("Rowing boats. ".repeat(1_000))
        app.place.onSaveEdit()
        // The hiker leaves the app at once, which goes on for a while before Android ends it.
        savedState.save()
        advanceUntilIdle()
        assertThat(stored(BOATHOUSE.id).name).isEqualTo("North Boathouse")

        restart()

        assertThat(app.wasEverEditing).isFalse()
        assertThat(app.place.uiState.value.row?.place?.name).isEqualTo("North Boathouse")
        // It is over for good: a later change of the place does not open it again.
        hikes.editPlace(HIKE_ID, BOATHOUSE.id, "Old Boathouse", symbol = null, note = "")
        advanceUntilIdle()
        assertThat(app.isEditing).isFalse()
    }

    @Test
    fun aSaveThatNeverReachedTheHikeComesBackAsAnOpenEdit() = runTest {
        launchApp()
        typeEdit()
        app.place.onSaveEdit()

        endProcess()

        assertThat(stored(BOATHOUSE.id)).isEqualTo(BOATHOUSE)
        assertEditIsOpenAsTyped()
    }

    @Test
    fun editTappedBeforeAnUnansweredSaveIsSettledOpensWhatWasTyped() = runTest {
        launchApp()
        typeEdit()
        app.place.onSaveEdit()
        savedState.save()

        val slowAnswer = restartWithTheSaveUnsettled()
        app.place.onStartEdit()
        advanceUntilIdle()

        assertEditIsOpenAsTyped()
        slowAnswer.complete(Unit)
        advanceUntilIdle()
        assertEditIsOpenAsTyped()
    }

    @Test
    fun editTappedBeforeASaveThatWentThroughIsSettledOpensThePlaceAsSaved() = runTest {
        launchApp()
        typeEdit()
        app.place.onSaveEdit()
        savedState.save()
        advanceUntilIdle()

        val slowAnswer = restartWithTheSaveUnsettled()
        app.place.onStartEdit()
        app.place.onEditNameChange("South Boathouse")
        slowAnswer.complete(Unit)
        advanceUntilIdle()

        assertThat(app.isEditing).isTrue()
        assertThat(app.place.editName.value).isEqualTo("South Boathouse")
        assertThat(app.place.uiState.value.editSymbol).isEqualTo(TrailPlaceSymbol.VIEWPOINT)
        assertThat(app.place.editNote.value).isEqualTo("Rowing boats.\nClosed in")
    }

    @Test
    fun aSecondTapOnSaveWhileOneIsUnderWayWritesNothing() = runTest {
        launchApp()
        typeEdit()
        hikes.nextPlaceSaveFailure = IOException("Disk full")

        app.place.onSaveEdit()
        app.place.onSaveEdit()
        advanceUntilIdle()

        assertThat(stored(BOATHOUSE.id)).isEqualTo(BOATHOUSE)
        assertThat(app.place.uiState.value.showSaveRefusal).isTrue()
        assertEditIsOpenAsTyped()
    }

    @Test
    fun theAnswerToACanceledSaveLeavesTheNextEditOpen() = runTest {
        for (failure in listOf(null, IOException("Disk full"))) {
            launchApp()
            typeEdit()
            hikes.nextPlaceSaveFailure = failure
            app.place.onSaveEdit()
            app.place.onCancelEdit()
            app.place.onStartEdit()
            app.place.onEditNameChange("South Boathouse")
            advanceUntilIdle()

            assertThat(app.place.uiState.value.showSaveRefusal).isEqualTo(failure != null)
            assertThat(app.isEditing).isTrue()
            assertThat(app.place.editName.value).isEqualTo("South Boathouse")
            app.end()
        }
    }

    @Test
    fun theFailureOfACanceledSaveIsNotTakenForTheAnswerToTheNextOne() = runTest {
        val busyHikes = BusyHikes(hikes)
        launchApp(busyHikes)
        typeEdit()
        hikes.nextPlaceSaveFailure = IOException("Disk full")
        val canceledSave = CompletableDeferred<Unit>().also { busyHikes.gate = it }
        app.place.onSaveEdit()
        advanceUntilIdle()
        app.place.onCancelEdit()
        app.place.onStartEdit()
        app.place.onEditNameChange("South Boathouse")
        val nextSave = CompletableDeferred<Unit>().also { busyHikes.gate = it }
        app.place.onSaveEdit()
        advanceUntilIdle()

        canceledSave.complete(Unit)
        advanceUntilIdle()
        savedState.save()
        nextSave.complete(Unit)
        advanceUntilIdle()
        assertThat(stored(BOATHOUSE.id).name).isEqualTo("South Boathouse")
        assertThat(app.isEditing).isFalse()

        restart()
        assertThat(app.wasEverEditing).isFalse()
    }

    @Test
    fun aSaveThatFailedLeavesTheEditOpenUnlessItWasCanceledMeanwhile() = runTest {
        launchApp()
        typeEdit()
        hikes.nextPlaceSaveFailure = IOException("Disk full")
        app.place.onSaveEdit()
        advanceUntilIdle()
        assertThat(app.place.uiState.value.showSaveRefusal).isTrue()
        endProcess()
        assertEditIsOpenAsTyped()

        hikes.nextPlaceSaveFailure = IOException("Disk full")
        app.place.onSaveEdit()
        app.place.onCancelEdit()
        advanceUntilIdle()
        assertThat(app.place.uiState.value.showSaveRefusal).isTrue()
        assertThat(app.isEditing).isFalse()
    }

    @Test
    fun aLaunchThatCannotOpenTheLibraryKeepsTheEditForTheNextOne() = runTest {
        launchApp()
        typeEdit()
        savedState.save()
        restart(hikes = FakeHikeRepository(emptyList()), library = LibraryStorage { LibraryStorageState.TEMPORARY })
        assertThat(app.wasEverEditing).isFalse()
        assertThat(app.place.uiState.value.isLibraryUnavailable).isTrue()

        endProcess()

        assertEditIsOpenAsTyped()
    }

    @Test
    fun anAppEndedAgainBeforeItReadTheHikeKeepsTheEdit() = runTest {
        launchApp()
        typeEdit()
        savedState.save()
        startNextProcess()
        assertThat(app.place.uiState.value.isLoaded).isFalse()

        endProcess()

        assertEditIsOpenAsTyped()
    }

    private fun TestScope.launchApp(hikes: HikeRepository = this@HikePlaceEditRestorationTest.hikes) {
        app = App(hikes)
        advanceUntilIdle()
    }

    private fun TestScope.typeEdit() {
        app.place.onStartEdit()
        app.place.onEditNameChange("North Boathouse")
        app.place.onEditSymbolChange(TrailPlaceSymbol.VIEWPOINT)
        app.place.onEditNoteChange("Rowing boats.\nClosed in ")
        advanceUntilIdle()
        assertThat(app.isEditing).isTrue()
    }

    private fun assertEditIsOpenAsTyped() {
        assertThat(app.isEditing).isTrue()
        assertThat(app.place.editName.value).isEqualTo("North Boathouse")
        assertThat(app.place.uiState.value.editSymbol).isEqualTo(TrailPlaceSymbol.VIEWPOINT)
        assertThat(app.place.editNote.value).isEqualTo("Rowing boats.\nClosed in ")
    }

    private fun assertPlaceIsGone() {
        assertThat(app.wasEverEditing).isFalse()
        assertThat(app.place.uiState.value.isLoaded).isTrue()
        assertThat(app.place.uiState.value.row).isNull()
    }

    private fun TestScope.endProcess() {
        savedState.save()
        restart()
    }

    private fun TestScope.restart(
        hikes: HikeRepository = this@HikePlaceEditRestorationTest.hikes,
        library: LibraryStorage = LibraryStorage.Durable
    ) {
        startNextProcess(hikes, library)
        advanceUntilIdle()
    }

    /** Ends the process and starts the next one, which has not run anything yet. */
    private fun startNextProcess(
        hikes: HikeRepository = this@HikePlaceEditRestorationTest.hikes,
        library: LibraryStorage = LibraryStorage.Durable
    ) {
        app.end()
        savedState.restart()
        app = App(hikes, library)
    }

    /** The place is on screen, and what the hike says of the *Save* before waits for the gate returned. */
    private fun TestScope.restartWithTheSaveUnsettled(): CompletableDeferred<Unit> {
        val busyHikes = BusyHikes(hikes)
        startNextProcess(busyHikes)
        // The screen asked for the hike as it was built. Who asks from here on waits.
        val gate = CompletableDeferred<Unit>().also { busyHikes.gate = it }
        advanceUntilIdle()
        assertThat(app.place.uiState.value.row).isNotNull()
        assertThat(app.isEditing).isFalse()
        return gate
    }

    private suspend fun stored(placeId: String): TrailPoint =
        requireNotNull(hikes.observeHike(HIKE_ID).first()).places.single { it.id == placeId }

    /** One process of the app with the place open, sharing only the hikes and the saved state with the last. */
    private inner class App(
        hikes: HikeRepository = this@HikePlaceEditRestorationTest.hikes,
        library: LibraryStorage = LibraryStorage.Durable
    ) {
        val place = HikePlaceDetailViewModel(
            rawHikeId = HIKE_ID.value,
            photoPinWords = EnglishPhotoPinWords,
            placeId = BOATHOUSE.id,
            hikeRepository = hikes,
            userSettingsRepository = FakeUserSettingsRepository(),
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            savedState = savedState.handle,
            libraryStorage = library
        )
        private val viewModels = ViewModelStore().apply { put("place", place) }
        private val screen = CoroutineScope(mainDispatcherRule.testDispatcher)

        var wasEverEditing = false
            private set
        val isEditing get() = place.uiState.value.isEditing

        init {
            screen.launch { place.uiState.collect { shown -> wasEverEditing = wasEverEditing || shown.isEditing } }
        }

        /** Whatever was still under way is cut off with the process. */
        fun end() {
            screen.cancel()
            viewModels.clear()
        }
    }

    /** Has whatever is asked of the hikes while a [gate] is set wait for it, like a busy database. */
    private class BusyHikes(private val repository: FakeHikeRepository) : HikeRepository by repository {
        var gate: CompletableDeferred<Unit>? = null

        override fun observeHike(hikeId: HikeId): Flow<Hike?> {
            val gate = gate
            return repository.observeHike(hikeId).onStart { gate?.await() }
        }

        override suspend fun editPlace(
            hikeId: HikeId,
            placeId: String,
            name: String,
            symbol: TrailPlaceSymbol?,
            note: String,
            coordinate: GeoCoordinate?
        ): Result<Boolean> {
            gate?.await()
            return repository.editPlace(hikeId, placeId, name, symbol, note, coordinate)
        }
    }

    private companion object {
        val HIKE_ID = HikeId("h-edit-restored")
        val BOATHOUSE = TrailPoint(
            id = "p-boathouse",
            hikeId = HIKE_ID,
            coordinate = GeoCoordinate(47.7185, 12.8318),
            name = "Boathouse",
            symbol = TrailPlaceSymbol.SHELTER.rawValue,
            note = "Rowing boats in summer"
        )

        /** Well under the megabyte or so that Android shares among everything the app saves. */
        const val SAVED_STATE_BYTES = 64 * 1024
    }
}
