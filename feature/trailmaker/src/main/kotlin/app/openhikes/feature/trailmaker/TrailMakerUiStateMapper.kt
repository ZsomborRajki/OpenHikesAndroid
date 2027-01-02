package app.openhikes.feature.trailmaker

import app.openhikes.core.model.CommonsAreaPhotoGroup
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteElevationSummary
import app.openhikes.core.model.TrailDraftDroppedPin
import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.model.TrailDraftFoundPlaces
import app.openhikes.core.model.TrailDraftRefusal
import app.openhikes.core.model.TrailDraftSelection
import app.openhikes.core.model.TrailDraftStopPromise
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailPlaceOrder
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailStopSlot
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.model.drawnAmong
import app.openhikes.core.model.foundPlaceShown
import app.openhikes.core.model.placesShown
import app.openhikes.core.model.stopPromise

/**
 * Snapshot parameters supplied by [TrailMakerViewModel] to project immutable [TrailMakerUiState].
 */
internal data class TrailMakerUiProjectionInput(
    val engine: TrailDraftEngine,
    val distanceUnit: DistanceUnit,
    val routeColoring: RouteColoring,
    val hasColoringSaveError: Boolean,
    val hasOfferedShading: Boolean,
    val isElevationAvailable: Boolean,
    val elevationSummary: RouteElevationSummary?,
    val isMeasuringElevation: Boolean,
    val canSnapToPaths: Boolean,
    val drawing: Boolean = false,
    val isRestoring: Boolean,
    val restoreFailure: TrailDraftRestoreFailure?,
    val startFreshFailed: Boolean,
    val isTemporaryStorage: Boolean,
    val isDrawingUnstored: Boolean = false,
    val isSaving: Boolean,
    val isClosing: Boolean,
    val closeFailure: TrailDraftCloseFailure?,
    val savedHikeId: HikeId? = null,
    val closeCompleted: Boolean = false,
    val hasUnseenStop: Boolean = false,
    val showCloseDialog: Boolean,
    val showNameDialog: Boolean,
    val namingStartedAtEpochMillis: Long?,
    val refusal: TrailDraftRefusal?,
    val savePathWarning: TrailLegSnap? = null,
    val droppedPin: TrailDraftDroppedPin?,
    val selection: TrailDraftSelection?,
    val placeCardAddress: String?,
    val pendingPlaceShare: PendingTrailPlaceShare? = null,
    val showPlaceShareFailure: Boolean = false,
    val currentMakerTip: FirstRunTip?,
    val followsPathsFromOfflineMaps: Boolean = false,
    val places: TrailMakerPlacesState = TrailMakerPlacesState(),
    /** The kinds the pins and rows are drawn by: the saved ones, which the chips can be ahead of. */
    val drawnPlaceSymbols: Set<TrailPlaceSymbol> = emptySet(),
    val photoCard: TrailPhotoCardInput? = null
)

/** The photo selected on the map, and the spot it was taken at with the others taken there. */
internal data class TrailPhotoCardInput(val photo: CommonsTrailPhoto, val spot: CommonsAreaPhotoGroup?)

/**
 * Pure mapper converting [TrailDraftEngine] and session chrome into [TrailMakerUiState].
 */
internal object TrailMakerUiStateMapper {
    fun map(input: TrailMakerUiProjectionInput): TrailMakerUiState {
        val engine = input.engine
        val rows = buildStopRows(engine)
        val climb = input.elevationSummary?.toRouteClimb()
        return TrailMakerUiState(
            travelMode = engine.travelMode,
            rows = rows,
            returnRow = buildReturnRow(engine),
            distanceMeters = engine.distanceMeters,
            travelTimeSeconds = if (engine.canBeSaved) engine.travelTimeSeconds(climb) else null,
            elevationSummary = input.elevationSummary,
            isMeasuringElevation = input.isMeasuringElevation,
            distanceUnit = input.distanceUnit,
            canBeSaved = engine.canBeSaved,
            isEmpty = engine.isEmpty,
            canSnapToPaths = input.canSnapToPaths,
            snapsToPaths = engine.snapsToPaths,
            drawing = input.drawing,
            routeColoring = input.routeColoring,
            showsColoringSection = engine.travelMode == TrailTravelMode.HIKING && input.hasOfferedShading,
            isElevationColoringAvailable = input.isElevationAvailable,
            hasColoringSaveError = input.hasColoringSaveError,
            isRouting = engine.isRouting,
            hasRetryableLegs = engine.hasRetryableLegs,
            worstLegSnap = engine.worstLegSnap,
            isRestoring = input.isRestoring,
            restoreFailure = input.restoreFailure,
            startFreshFailed = input.startFreshFailed,
            isTemporaryStorage = input.isTemporaryStorage,
            isDrawingUnstored = input.isDrawingUnstored,
            isSaving = input.isSaving,
            isClosing = input.isClosing,
            closeFailure = input.closeFailure,
            savedHikeId = input.savedHikeId,
            closeCompleted = input.closeCompleted,
            hasUnseenStop = input.hasUnseenStop,
            showCloseDialog = input.showCloseDialog,
            showNameDialog = input.showNameDialog,
            namingStartedAtEpochMillis = input.namingStartedAtEpochMillis,
            refusal = input.refusal,
            savePathWarning = input.savePathWarning,
            placeCard = buildPlaceCard(input),
            pendingPlaceShare = input.pendingPlaceShare,
            showPlaceShareFailure = input.showPlaceShareFailure,
            activeTip = if (input.drawing) null else resolveActiveTip(engine, input.currentMakerTip),
            followsPathsFromOfflineMaps = input.followsPathsFromOfflineMaps,
            places = input.places
        )
    }

    private fun resolveActiveTip(engine: TrailDraftEngine, currentMakerTip: FirstRunTip?): FirstRunTip? {
        if (!engine.canBeSaved) return null
        return when (currentMakerTip) {
            FirstRunTip.MAKER_MAP_STOPS -> FirstRunTip.MAKER_MAP_STOPS
            FirstRunTip.MAKER_ROUTE_CHOICE -> if (engine.legs.any { it.alternatives.isNotEmpty() }) {
                FirstRunTip.MAKER_ROUTE_CHOICE
            } else {
                null
            }
            else -> null
        }
    }

    private fun buildStopRows(engine: TrailDraftEngine): List<TrailStopRowItem> =
        engine.slots.mapIndexed { position, slot ->
            when (slot) {
                is TrailStopSlot.Open -> TrailStopRowItem(
                    slotId = slot.id,
                    position = position,
                    isOpen = true,
                    waypointId = null,
                    role = slot.role,
                    name = "",
                    distanceMeters = 0.0,
                    arrivingSnap = null,
                    pointNumber = null,
                    canMoveUp = false,
                    canMoveDown = false
                )
                is TrailStopSlot.Point -> {
                    val wp = engine.waypoints[slot.waypointIndex]
                    TrailStopRowItem(
                        slotId = slot.id,
                        position = position,
                        isOpen = false,
                        waypointId = wp.id,
                        role = engine.roleOfWaypointAt(slot.waypointIndex),
                        name = wp.name,
                        distanceMeters = engine.distanceAlongLineToWaypointAt(slot.waypointIndex),
                        arrivingSnap = engine.legArrivingAtWaypointAt(slot.waypointIndex)?.snap,
                        pointNumber = slot.waypointIndex + 1,
                        canMoveUp = slot.waypointIndex > 0,
                        canMoveDown = slot.waypointIndex < engine.waypoints.lastIndex,
                        heightMeters = wp.heightMeters
                    )
                }
            }
        }

    private fun buildReturnRow(engine: TrailDraftEngine): TrailReturnRowState? = when {
        engine.returnsToStart -> TrailReturnRowState(
            isClosed = true,
            loopDistanceMeters = engine.distanceMeters,
            wayBackSnap = engine.returnLeg?.snap
        )
        engine.offersReturnToStart -> TrailReturnRowState(isClosed = false)
        else -> null
    }

    /** A found place's card: named as its row in the sheet names it, offered as a stop where it stands. */
    private fun foundPlaceCard(
        place: TrailPoint,
        promise: TrailDraftStopPromise,
        placeCardAddress: String?
    ): TrailPlaceCardState = TrailPlaceCardState(
        isDroppedPin = false,
        waypointId = null,
        role = null,
        title = place.name,
        offersClosingLoop = promise.offersClosingLoop,
        placementHint = promise.hint,
        nameForStop = place.name,
        distanceAlongRouteMeters = null,
        coordinate = place.coordinate,
        address = placeCardAddress,
        preferredLegEnds = null,
        heightMeters = place.elevationMeters,
        placeId = place.id,
        placeSymbol = place.symbolKind
    )

    /**
     * A Commons photo's card: titled *Photo*, at the spot the camera stood, offered as a stop there.
     * A photo has nothing to remove: the *Photos* chip takes photos off the map.
     */
    private fun photoCard(
        input: TrailPhotoCardInput,
        promise: TrailDraftStopPromise,
        placeCardAddress: String?
    ): TrailPlaceCardState {
        val photo = input.photo
        val members = input.spot?.photos.orEmpty()
        val index = members.indexOfFirst { it.id == photo.id }
        return TrailPlaceCardState(
            isDroppedPin = false,
            waypointId = null,
            role = null,
            title = "",
            offersClosingLoop = promise.offersClosingLoop,
            placementHint = promise.hint,
            nameForStop = "",
            distanceAlongRouteMeters = null,
            coordinate = photo.coordinate,
            address = placeCardAddress,
            preferredLegEnds = null,
            photo = TrailPlaceCardPhoto(
                photoId = photo.id,
                filePath = photo.localFilePath,
                capturedAtEpochMillis = photo.capturedAtEpochMillis,
                credit = photo.credit,
                position = if (index >= 0) index + 1 else 1,
                count = members.size.coerceAtLeast(1),
                previousPhotoId = members.getOrNull(index - 1)?.id?.takeIf { index > 0 },
                nextPhotoId = members.getOrNull(index + 1)?.id?.takeIf { index >= 0 }
            )
        )
    }

    private fun buildPlaceCard(input: TrailMakerUiProjectionInput): TrailPlaceCardState? {
        val engine = input.engine
        val droppedPin = input.droppedPin
        val selection = input.selection
        val placeCardAddress = input.placeCardAddress
        val photoCard = input.photoCard
        val promise = engine.stopPromise(selection, droppedPin, photoSpot = photoCard?.photo?.coordinate) ?: return null
        return when (selection) {
            null -> null
            TrailDraftSelection.DroppedPin -> droppedPin?.let { spot ->
                TrailPlaceCardState(
                    isDroppedPin = true,
                    waypointId = null,
                    role = null,
                    title = spot.name,
                    offersClosingLoop = promise.offersClosingLoop,
                    placementHint = promise.hint,
                    nameForStop = spot.name,
                    distanceAlongRouteMeters = null,
                    coordinate = spot.coordinate,
                    address = placeCardAddress,
                    preferredLegEnds = spot.legEnds
                )
            }
            is TrailDraftSelection.Place -> {
                val place = engine.foundPlaceShown(selection.placeId, input.drawnPlaceSymbols)
                place?.let { foundPlaceCard(it, promise, placeCardAddress) }
            }
            is TrailDraftSelection.Photo -> photoCard?.let { photoCard(it, promise, placeCardAddress) }
            is TrailDraftSelection.Stop -> {
                val index = engine.waypoints.indexOfFirst { it.id == selection.waypointId }
                if (index < 0) {
                    null
                } else {
                    val wp = engine.waypoints[index]
                    val role = engine.roleOfWaypointAt(index)
                    TrailPlaceCardState(
                        isDroppedPin = false,
                        waypointId = wp.id,
                        role = role,
                        // The card words its heading as the stop's row does; see [TrailStopLine].
                        title = wp.name,
                        offersClosingLoop = promise.offersClosingLoop,
                        placementHint = null,
                        nameForStop = wp.name,
                        distanceAlongRouteMeters = engine.distanceAlongLineToWaypointAt(index).takeIf { it > 0.0 },
                        coordinate = wp.coordinate,
                        address = placeCardAddress,
                        preferredLegEnds = null,
                        heightMeters = wp.heightMeters
                    )
                }
            }
        }
    }
}

/**
 * The found places the sheet lists, as the map shows them ([TrailDraftEngine.placesShown]), in the
 * order a hiker walking the line meets them, each saying whether the line passes it. Both come from
 * [found], so the order and *On Trail* are always about the same line.
 */
internal fun foundPlaceRows(
    engine: TrailDraftEngine,
    shownSymbols: Set<TrailPlaceSymbol>,
    found: FoundPlacesAlongLine
): List<TrailFoundPlaceRow> {
    val shown = engine.placesShown(shownSymbols, among = found.places)
    if (shown.isEmpty()) return emptyList()
    val ofShownKinds = found.places.mapNotNull { it.drawnAmong(shownSymbols) }
    val passed = TrailDraftFoundPlaces.onTheLine(ofShownKinds, found.anchors).mapTo(HashSet()) { it.id }
    return TrailPlaceOrder.ordered(shown, found.anchors).map { row ->
        TrailFoundPlaceRow(
            id = row.id,
            name = row.place.name,
            symbol = row.place.symbolKind,
            isOnTheLine = row.id in passed
        )
    }
}

/**
 * The spots *Search This Area* found photos at, as the map shows them, nearest the middle of the
 * searched area first, each saying whether the line passes it. That alone comes from the last
 * measurement, [passed] by photo ID, so a photo no longer held has no row; a spot is listed once
 * one of its photos has been measured, as a found place is.
 */
internal fun foundPhotoRows(
    spots: List<CommonsAreaPhotoGroup>,
    passed: Map<String, Boolean>
): List<TrailFoundPhotoRow> = spots.mapNotNull { spot ->
    val measured = spot.photos.mapNotNull { passed[it.id] }
    if (measured.isEmpty()) {
        null
    } else {
        TrailFoundPhotoRow(
            groupId = spot.id,
            coverPhotoId = spot.cover.id,
            coverFilePath = spot.cover.localFilePath,
            count = spot.count,
            capturedAtEpochMillis = spot.cover.capturedAtEpochMillis,
            isOnTheLine = measured.any { it }
        )
    }
}

/** One line for a tap that asked for places, photos, or both. */
internal object TrailPlaceSearchNotices {
    /**
     * What the sheet says after a tap: a search that could not be asked says why, first the places'
     * reason, then the photos'. *Nothing mapped here* only when every search that was asked came back
     * empty; photos found beside no places are not nothing.
     */
    fun combined(
        places: TrailPlaceSearchNotice?,
        photos: TrailPhotoSearchAnswer?,
        placesAsked: Boolean
    ): TrailPlaceSearchNotice? {
        val photoOutage = (photos as? TrailPhotoSearchAnswer.Unanswered)?.outage?.let(::noticeOf)
        val placesAnswered = places == TrailPlaceSearchNotice.NOTHING_HERE ||
            places == TrailPlaceSearchNotice.EVERYTHING_HELD
        return when {
            places != null && !placesAnswered -> places
            photoOutage != null -> photoOutage
            places == TrailPlaceSearchNotice.EVERYTHING_HELD -> places
            photos == TrailPhotoSearchAnswer.Found -> null
            places == TrailPlaceSearchNotice.NOTHING_HERE -> places
            photos == TrailPhotoSearchAnswer.NoneFound && !placesAsked -> TrailPlaceSearchNotice.NOTHING_HERE
            else -> null
        }
    }

    private fun noticeOf(outage: PlaceSearchOutage): TrailPlaceSearchNotice = when (outage) {
        PlaceSearchOutage.OFFLINE -> TrailPlaceSearchNotice.PHOTOS_OFFLINE
        PlaceSearchOutage.DATA_SAVER -> TrailPlaceSearchNotice.PHOTOS_DATA_SAVER
        PlaceSearchOutage.RATE_LIMITED -> TrailPlaceSearchNotice.PHOTOS_RATE_LIMITED
        PlaceSearchOutage.UNAVAILABLE -> TrailPlaceSearchNotice.PHOTOS_UNAVAILABLE
    }
}
