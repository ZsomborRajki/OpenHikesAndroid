package app.openhikes.feature.trailmaker

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.model.TrailDraftFoundPhotos
import app.openhikes.core.model.TrailDraftFoundPlaces
import app.openhikes.core.model.TrailDraftRefusal
import app.openhikes.core.model.TrailLeg
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailPlaceOrder
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.InteractionHaptics
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Saving a drawing as a hike and leaving Trail Maker: the name question, the wait for paths and the
 * warning about those that are missing, the save, and Close, Discard, Keep for Later and Back.
 *
 * A drawing is never lost, saved twice or left half stored: [state] is the one place that says how
 * far a save or a way out is, and each begins only from a drawing that can be edited. One that stops
 * goes through [stop], which hands the drawing back to the hiker and has [Host.onEditingAgain] pick
 * up what it held off.
 */
@Suppress("LongParameterList", "TooManyFunctions")
internal class TrailDraftExit(
    private val scope: CoroutineScope,
    private val engine: TrailDraftEngine,
    private val draftRepository: TrailDraftRepository,
    private val hikeRepository: HikeRepository,
    private val writeCoordinator: TrailDraftWriteCoordinator,
    private val clock: OpenHikesClock,
    private val haptics: InteractionHaptics,
    private val defaultDispatcher: CoroutineDispatcher,
    private val drawing: TrailDrawingController,
    private val backgroundQueues: TrailDraftBackgroundQueues,
    private val elevation: TrailDraftElevationController,
    private val found: TrailDraftFoundController,
    private val host: Host
) {
    /** The rest of Trail Maker, as far as a save or a way out needs it. */
    interface Host {
        /** The drawing was read, and nothing in [state] is under way. */
        val canMutateDraft: Boolean

        /** This launch cannot store a drawing; see [TrailMakerUiState.isTemporaryStorage]. */
        val isTemporaryStorage: Boolean

        fun cancelDrag()

        /** The line to save is settled: what would change or measure it, and what covers it, ends. */
        fun onSaveStarted()

        /** Legs were refused their paths, a change to the line like any other. */
        fun onLineChanged()

        /**
         * A save or a way out stopped, and the drawing can be edited again. Paths, names and
         * measurements that were held off or refused meanwhile are taken up again here, and the
         * screen is told of it all.
         */
        fun onEditingAgain()

        /** The drawing is a hike now, or discarded, and nothing of it is to stay on the map. */
        fun onDrawingGone()

        /** *Show on Map* in the warning about paths. */
        fun frame(coordinates: List<GeoCoordinate>)

        fun onStateChanged()
    }

    var state: TrailDraftExitState = TrailDraftExitState.Editing
        private set

    val closeFailure: TrailDraftCloseFailure?
        get() = when ((state as? TrailDraftExitState.Refused)?.way) {
            null -> null
            TrailDraftWayOut.KeepForLater -> if (host.isTemporaryStorage) {
                TrailDraftCloseFailure.KEEP_FOR_LATER_TEMPORARY
            } else {
                TrailDraftCloseFailure.KEEP_FOR_LATER
            }
            TrailDraftWayOut.Discard -> TrailDraftCloseFailure.DISCARD
            is TrailDraftWayOut.FinishSave -> TrailDraftCloseFailure.CLEAR_AFTER_SAVE
        }

    /** See [TrailMakerUiState.hasUnseenStop]. */
    var hasUnseenStop: Boolean = false
        private set
    var showCloseDialog: Boolean = false
        private set
    var showNameDialog: Boolean = false
        private set
    var namingStartedAtEpochMillis: Long? = null
        private set
    var refusal: TrailDraftRefusal? = null
        private set
    var savePathWarning: TrailLegSnap? = null
        private set

    private val nameDraftFlow = MutableStateFlow("")

    /** The trail's name as it is typed; see [TrailMakerViewModel.nameDraft]. */
    val nameDraft: StateFlow<String> = nameDraftFlow.asStateFlow()

    /** The latest change, including removing the last stop, is pending or was refused. */
    var isDrawingUnstored: Boolean = false
        private set
    private var pendingDraftWrite: Deferred<Result<Unit>>? = null

    /**
     * The legs without a mapped path the hiker was told of as a save stopped, as they were then; see
     * [saveOnceTold]. Forgotten with the hiker's next change to the line, and when a path is asked for
     * again, but not when a finished download gives one of them a path: nobody has to be told of that.
     */
    private var toldLegs: List<TrailLeg> = emptyList()
    private var savedHikeWatch: Job? = null

    /** The line is another one, or is asked about again, so the next save tells of its missing paths. */
    fun forgetToldLegs() {
        toldLegs = emptyList()
    }

    /** Stores the drawing as it is now. Back waits for the latest of these writes. */
    fun storeDrawing() {
        val write = writeCoordinator.enqueueWrite(draftRepository, engine.toStoredDraft())
        pendingDraftWrite = write
        isDrawingUnstored = true
        scope.launch {
            val written = write.await()
            if (pendingDraftWrite !== write) return@launch
            pendingDraftWrite = null
            isDrawingUnstored = written.isFailure
            host.onStateChanged()
        }
    }

    fun onAction(action: TrailMakerAction) {
        when (action) {
            TrailMakerAction.OpenSaveDialog -> openSaveDialog()
            is TrailMakerAction.UpdateNameDraft -> {
                if (host.canMutateDraft) nameDraftFlow.value = action.value
            }
            is TrailMakerAction.PathWarning -> onPathWarningAction(action)
            TrailMakerAction.DismissCloseDialog -> {
                showCloseDialog = false
                host.onStateChanged()
            }
            TrailMakerAction.DismissNameDialog -> {
                showNameDialog = false
                host.onStateChanged()
            }
            TrailMakerAction.DismissRefusal -> {
                refusal = null
                host.onStateChanged()
            }
            TrailMakerAction.DismissCloseFailure -> {
                if (state is TrailDraftExitState.Refused) state = TrailDraftExitState.Editing
                host.onStateChanged()
            }
            else -> Unit
        }
    }

    /** See [TrailMakerViewModel.onBackRequested]. */
    fun onBackRequested(onBack: () -> Unit): Boolean {
        val isStored = if (host.isTemporaryStorage) engine.isEmpty else !isDrawingUnstored
        val isAnswered = if (isStored) !state.isBusy else host.canMutateDraft
        when {
            !isAnswered -> Unit
            isStored -> onBack()
            host.isTemporaryStorage -> {
                showCloseDialog = true
                host.onStateChanged()
            }
            else -> {
                val way = if (engine.isEmpty) TrailDraftWayOut.Discard else TrailDraftWayOut.KeepForLater
                leave(way, pendingDraftWrite)
            }
        }
        return isAnswered && !state.isClosing
    }

    /** The screen has shown why a save or a close stopped; see [TrailMakerUiState.hasUnseenStop]. */
    fun onStopSeen() {
        if (!hasUnseenStop) return
        hasUnseenStop = false
        host.onStateChanged()
    }

    /** The screen has gone where [TrailDraftExitState.Left] sent it; returns whether there was one. */
    fun consumeNavigation(): Boolean {
        if (state !is TrailDraftExitState.Left) return false
        savedHikeWatch?.cancel()
        state = TrailDraftExitState.Editing
        host.onStateChanged()
        return true
    }

    fun onCloseRequested() {
        if (!host.canMutateDraft) return
        if (engine.isEmpty) {
            discard()
        } else {
            showCloseDialog = true
            host.onStateChanged()
        }
    }

    fun onDiscardTrail() {
        if (!host.canMutateDraft) return
        showCloseDialog = false
        discard()
    }

    /** A drawing on temporary storage was never written, so there is nothing to clear before leaving. */
    private fun discard() {
        if (host.isTemporaryStorage) {
            finishLeaving(TrailDraftWayOut.Discard, isWritten = true)
        } else {
            leave(TrailDraftWayOut.Discard)
        }
    }

    fun onKeepForLater() {
        if (!host.canMutateDraft) return
        showCloseDialog = false
        if (host.isTemporaryStorage) {
            // Refused without a try: nothing was held off, so there is nothing to take up again.
            state = TrailDraftExitState.Refused(TrailDraftWayOut.KeepForLater)
            host.onStateChanged()
            return
        }
        leave(TrailDraftWayOut.KeepForLater)
    }

    /** Try Again on a close failure: finishes the same way out the hiker already chose. */
    fun onRetryClose() {
        val way = (state as? TrailDraftExitState.Refused)?.way ?: return
        if (!host.canMutateDraft || (host.isTemporaryStorage && way == TrailDraftWayOut.KeepForLater)) return
        leave(way)
    }

    /**
     * Clears a stored drawing that could not be read, and then calls [onAnswered]. Back waits for it
     * as for a way out, and a refusal is for the screen to show as any other is.
     */
    fun startFresh(onAnswered: (isCleared: Boolean) -> Unit) {
        state = TrailDraftExitState.StartingFresh
        host.onStateChanged()
        scope.launch {
            val cleared = writeCoordinator.writeAndAwait(draftRepository, StoredTrailDraft.Empty)
            state = TrailDraftExitState.Editing
            if (cleared.isFailure) hasUnseenStop = true
            onAnswered(cleared.isSuccess)
        }
    }

    /**
     * Save on a drawing that already is a hike, one whose drawing storage refused to clear, asks to
     * finish that clear instead of adding a second copy to My Hikes. Paths still on their way, as
     * they are when Trail Maker has just opened, are waited for first: until then the line on screen
     * is not the saved one. What has not arrived in time leaves the drawing a new trail.
     */
    private fun openSaveDialog() {
        if (!host.canMutateDraft) return
        val savedAs = writeCoordinator.savedStillStored
        if (savedAs == null) {
            askForName()
            host.onStateChanged()
            return
        }
        scope.launch {
            val waits = !savableNow().isSettled && hikeRepository.observeHike(savedAs).first() != null
            if (!host.canMutateDraft) return@launch
            if (waits) {
                holdForPaths()
                awaitPaths()
                val isAlreadySaved = isExactlySavedAs(savedAs)
                if (!isAlreadySaved) askForName()
                stop(
                    if (isAlreadySaved) {
                        TrailDraftExitState.Refused(TrailDraftWayOut.FinishSave(savedAs))
                    } else {
                        TrailDraftExitState.Editing
                    }
                )
                return@launch
            }
            val isAlreadySaved = isExactlySavedAs(savedAs)
            if (!host.canMutateDraft) return@launch
            if (isAlreadySaved) {
                state = TrailDraftExitState.Refused(TrailDraftWayOut.FinishSave(savedAs))
            } else {
                askForName()
            }
            host.onStateChanged()
        }
    }

    private fun askForName() {
        namingStartedAtEpochMillis = clock.nowEpochMillis()
        nameDraftFlow.value = ""
        savePathWarning = null
        showNameDialog = true
    }

    fun onConfirmSave() {
        // A second tap as the name question closes is no answer to the warning that took its place.
        if (!host.canMutateDraft || savePathWarning != null) return
        showNameDialog = false
        startSave()
    }

    private fun startSave() {
        val madeOn = namingStartedAtEpochMillis ?: clock.nowEpochMillis()
        when {
            !engine.canBeSaved -> {
                refuseSave(TrailDraftRefusal.TOO_SHORT)
                host.onStateChanged()
            }
            engine.isRouting || drawing.pending -> saveOnceRouted(madeOn)
            else -> saveOnceTold(madeOn)
        }
    }

    private fun refuseSave(reason: TrailDraftRefusal) {
        haptics.signal(InteractionHaptic.FAILED)
        refusal = reason
    }

    /** One answer per warning: a second tap finds it gone. */
    private fun onPathWarningAction(action: TrailMakerAction.PathWarning) {
        if (!host.canMutateDraft || savePathWarning == null) return
        savePathWarning = null
        when (action) {
            TrailMakerAction.SaveWithoutPath -> startSave()
            TrailMakerAction.RetryPathsAndSave -> {
                forgetToldLegs()
                backgroundQueues.resolveLegs(retryingRefusals = true)
                startSave()
            }
            TrailMakerAction.ShowLegsWithoutPath -> {
                host.onStateChanged()
                // The place told of, even when a download has given its legs a path meanwhile.
                host.frame(toldLegs.flatMap { it.coordinates })
            }
            TrailMakerAction.DismissPathWarning -> host.onStateChanged()
        }
    }

    /**
     * Saves the line as it is, unless part of it follows no mapped path and the hiker has not been
     * told: that stops the save with a warning. The route card says it too, but only its header is in
     * sight at the sheet's lowest height, and a leg can fail while the name question covers all of it.
     * So it makes no difference when the leg failed: before the question, behind it, or after it.
     */
    private fun saveOnceTold(madeOn: Long) {
        val withoutPath = engine.legs.filter { it.snap.isDegraded }
        val told = toldLegs.mapTo(HashSet()) { it.ends }
        if (withoutPath.all { it.ends in told }) {
            saveDrawing(madeOn)
            return
        }
        toldLegs = withoutPath
        savePathWarning = engine.worstLegSnap
        stop()
    }

    /**
     * A leg still asked of the router, often the way back *Back to Start* just added, is drawn
     * straight until it answers: the save waits for it rather than keep that line. One that comes
     * back without a mapped path stops the save; see [saveOnceTold].
     *
     * Back is held meanwhile, and a slow server can take minutes over a long leg, so the wait has a
     * limit: what has not arrived by then counts as not answered, and stops the save the same way.
     */
    private fun saveOnceRouted(madeOn: Long) {
        holdForPaths()
        scope.launch {
            if (!awaitPaths()) stopAskingForPaths()
            // Checked again as the drawing is now, not as it was when Save was tapped.
            if (engine.canBeSaved) {
                saveOnceTold(madeOn)
            } else {
                refuseSave(TrailDraftRefusal.TOO_SHORT)
                stop()
            }
        }
    }

    private fun holdForPaths() {
        host.cancelDrag()
        state = TrailDraftExitState.WaitingForPaths
        host.onStateChanged()
    }

    /** Whether every path arrived within the limit. */
    private suspend fun awaitPaths(): Boolean = withTimeoutOrNull(PATHS_WAIT_LIMIT_MILLIS) {
        drawing.awaitSettled()
        backgroundQueues.awaitRoutingSettled()
    } != null

    /** Keeps a line still being matched as it was drawn, and flags the legs that got no answer. */
    private fun stopAskingForPaths() {
        drawing.refuseUnmatched()
        backgroundQueues.refuseUnanswered()
        host.onLineChanged()
    }

    private fun saveDrawing(madeOn: Long) {
        val titleInput = nameDraftFlow.value
        val distanceMeters = engine.distanceMeters
        val foundPlaces = found.placesOfShownKinds
        val foundPhotos = found.shownPhotos
        val rawRoute = engine.routeCoordinates
        val route = elevation.samples?.interpolating(rawRoute) ?: rawRoute
        state = TrailDraftExitState.Saving
        showCloseDialog = false
        host.onSaveStarted()
        // Back waits for the save, but Android can still end the screen, so the save, the clear of
        // the drawing after it and the photos it copies are not this editor's to end.
        val save = writeCoordinator.enqueueSave(draftRepository, engine.toStoredDraft()) { hikeId ->
            hikeRepository.saveDrawnTrail(
                title = titleInput,
                distanceMeters = distanceMeters,
                route = route,
                madeOnEpochMillis = madeOn,
                places = placesPassed(foundPlaces, route),
                commonsPhotos = photosPassed(foundPhotos, route),
                hikeId = hikeId
            )
        }
        found.keepFilesFor(save)
        scope.launch {
            save.await().fold(
                onSuccess = { saved ->
                    nameDraftFlow.value = ""
                    namingStartedAtEpochMillis = null
                    finishLeaving(TrailDraftWayOut.FinishSave(saved.hikeId), isWritten = saved.isDraftCleared)
                },
                onFailure = {
                    refuseSave(TrailDraftRefusal.NOT_SAVED)
                    stop()
                }
            )
        }
    }

    /**
     * What a save keeps of [places]: only the ones [route] passes. Measured for the line being
     * saved rather than read off the rows, which can still be about the line before it.
     */
    private suspend fun placesPassed(places: List<TrailPoint>, route: List<RouteCoordinate>): List<TrailPoint> =
        if (places.isEmpty()) {
            emptyList()
        } else {
            withContext(defaultDispatcher) {
                TrailDraftFoundPlaces.onTheLine(places, TrailPlaceOrder.anchors(places, route))
            }
        }

    /** What a save keeps of [photos]: only the ones [route] passes, pinned onto it. */
    private suspend fun photosPassed(
        photos: List<CommonsTrailPhoto>,
        route: List<RouteCoordinate>
    ): List<CommonsTrailPhoto> = if (photos.isEmpty()) {
        emptyList()
    } else {
        withContext(defaultDispatcher) { TrailDraftFoundPhotos.onTheLine(photos, route) }
    }

    /**
     * Whether clearing the drawing would lose nothing: [hikeId] is still in My Hikes and has all that
     * a save would write now. Its line is point for point the one on screen, with no path left to
     * arrive, and the places and photos a save would keep are among its own. In any doubt the
     * drawing is a new trail, since a hike saved twice can be deleted and a drawing cleared is gone.
     *
     * The hike is read last and nothing suspends after it, so one deleted while the places and photos
     * were placed on the line is not taken for saved, nor is a drawing that changed meanwhile.
     */
    private suspend fun isExactlySavedAs(hikeId: HikeId): Boolean {
        val drawn = savableNow()
        val places = placesPassed(drawn.places, drawn.line)
        val photos = photosPassed(drawn.photos, drawn.line)
        val hike = hikeRepository.observeHike(hikeId).first() ?: return false
        val savedPhotoPages = hike.photos.mapNotNullTo(HashSet()) { it.license?.sourceUrl }
        return drawn.isSettled &&
            drawn == savableNow() &&
            hike.route.map { it.coordinate } == drawn.line.map { it.coordinate } &&
            places.all { place -> hike.places.any { it.isSavedFrom(place) } } &&
            photos.all { it.credit.license.sourceUrl in savedPhotoPages }
    }

    private fun savableNow() = SavableDrawing(
        line = engine.routeCoordinates,
        places = found.placesOfShownKinds,
        photos = found.shownPhotos,
        isSettled = !engine.isRouting && !drawing.pending
    )

    /** A saved place has an id of its own, so it is told by what it is and where it stands. */
    private fun TrailPoint.isSavedFrom(found: TrailPoint): Boolean = osm?.elementKey == found.osm?.elementKey &&
        coordinate == found.coordinate &&
        symbol == found.symbol

    /**
     * Writes what [way] leaves behind and only then leaves. The drawing stays in memory until the
     * write lands, and edits are frozen meanwhile so nothing is written after it. A refused write
     * keeps Trail Maker open on the drawing, rather than reopening an older one later or bringing
     * back one that was discarded or saved.
     *
     * Back can use the current drawing's [pendingWrite]. Once refused, it needs a fresh write.
     */
    private fun leave(way: TrailDraftWayOut, pendingWrite: Deferred<Result<Unit>>? = null) {
        val snapshot = when (way) {
            TrailDraftWayOut.KeepForLater -> engine.toStoredDraft()
            TrailDraftWayOut.Discard, is TrailDraftWayOut.FinishSave -> StoredTrailDraft.Empty
        }
        drawing.pause()
        state = TrailDraftExitState.Leaving
        host.onStateChanged()
        scope.launch {
            // Asked again now that the drawing cannot change: the question may have stood open while
            // a path arrived or the hike was deleted.
            if (way is TrailDraftWayOut.FinishSave && !isExactlySavedAs(way.hikeId)) {
                askForName()
                stop()
                return@launch
            }
            val written = pendingWrite?.await() ?: writeCoordinator.writeAndAwait(draftRepository, snapshot)
            finishLeaving(way, isWritten = written.isSuccess)
        }
    }

    /**
     * Leaves by [way] once what it leaves behind [isWritten], or stays and says it was refused.
     *
     * Leaving is state for the screen to act on, and not a callback kept since the tap: the activity
     * may have been recreated meanwhile, with a back stack of its own. Until the screen has gone
     * ([consumeNavigation]) nothing is edited and Back waits, as during the write.
     */
    private fun finishLeaving(way: TrailDraftWayOut, isWritten: Boolean) {
        if (!isWritten) {
            if (way is TrailDraftWayOut.FinishSave) haptics.signal(InteractionHaptic.FAILED)
            stop(TrailDraftExitState.Refused(way))
            return
        }
        // Whatever an earlier write refused, what is stored now is what this leaves behind.
        pendingDraftWrite = null
        isDrawingUnstored = false
        when (way) {
            TrailDraftWayOut.KeepForLater -> {
                state = TrailDraftExitState.Left()
                host.onStateChanged()
            }
            TrailDraftWayOut.Discard -> {
                state = TrailDraftExitState.Left()
                host.onDrawingGone()
            }
            is TrailDraftWayOut.FinishSave -> {
                haptics.signal(InteractionHaptic.SUCCEEDED)
                state = TrailDraftExitState.Left(way.hikeId)
                host.onDrawingGone()
                closeOnceDeleted(way.hikeId)
            }
        }
    }

    /** Ends a save or a way out that did not happen, with the drawing in the hiker's hands again. */
    private fun stop(stopped: TrailDraftExitState = TrailDraftExitState.Editing) {
        state = stopped
        hasUnseenStop = true
        host.onEditingAgain()
    }

    /**
     * A screen that covers Trail Maker can delete the saved hike before this one is back to open it.
     * There is only Trail Maker left to close then.
     */
    private fun closeOnceDeleted(hikeId: HikeId) {
        savedHikeWatch = scope.launch {
            hikeRepository.observeHike(hikeId)
                .catch { error -> if (error !is IOException) throw error }
                .collect { hike ->
                    if (hike == null) {
                        state = TrailDraftExitState.Left()
                        host.onStateChanged()
                    }
                }
        }
    }

    /**
     * What a save started now would be made from, and whether a path is still to arrive: of [places]
     * and [photos] it keeps the ones [line] passes.
     */
    private data class SavableDrawing(
        val line: List<RouteCoordinate>,
        val places: List<TrailPoint>,
        val photos: List<CommonsTrailPhoto>,
        val isSettled: Boolean
    )

    companion object {
        /** How long a save waits for paths still being asked for before it stops; see [saveOnceRouted]. */
        const val PATHS_WAIT_LIMIT_MILLIS = 15_000L
    }
}
