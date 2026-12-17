package app.openhikes.feature.trailmaker

import app.openhikes.core.common.HikeTitle
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteElevationSummary
import app.openhikes.core.model.TrailDraftDroppedPin
import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.model.TrailDraftRefusal
import app.openhikes.core.model.TrailDraftSelection
import app.openhikes.core.model.TrailDraftStopPromise
import app.openhikes.core.model.TrailPlaceOrder
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailStopSlot
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.model.placesOnTheLine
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
    val isRestoring: Boolean,
    val isSaving: Boolean,
    val isClosing: Boolean,
    val closeFailure: TrailDraftCloseFailure?,
    val showCloseDialog: Boolean,
    val showNameDialog: Boolean,
    val namingStartedAtEpochMillis: Long?,
    val nameDraft: String,
    val refusal: TrailDraftRefusal?,
    val stopSearch: TrailStopSearchUiState?,
    val droppedPin: TrailDraftDroppedPin?,
    val selection: TrailDraftSelection?,
    val placeCardAddress: String?,
    val currentMakerTip: FirstRunTip?,
    val followsPathsFromOfflineMaps: Boolean = false,
    val places: TrailMakerPlacesState = TrailMakerPlacesState()
)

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
            routeColoring = input.routeColoring,
            showsColoringSection = engine.travelMode == TrailTravelMode.HIKING && input.hasOfferedShading,
            isElevationColoringAvailable = input.isElevationAvailable,
            hasColoringSaveError = input.hasColoringSaveError,
            isRouting = engine.isRouting,
            hasRetryableLegs = engine.hasRetryableLegs,
            worstLegSnap = engine.worstLegSnap,
            isRestoring = input.isRestoring,
            isSaving = input.isSaving,
            isClosing = input.isClosing,
            closeFailure = input.closeFailure,
            showCloseDialog = input.showCloseDialog,
            showNameDialog = input.showNameDialog,
            namePlaceholder = input.namingStartedAtEpochMillis?.let { HikeTitle.drawn(null, it) }.orEmpty(),
            nameDraft = input.nameDraft,
            refusal = input.refusal,
            stopSearch = input.stopSearch,
            placeCard = buildPlaceCard(engine, input.droppedPin, input.selection, input.placeCardAddress),
            activeTip = resolveActiveTip(engine, input.currentMakerTip),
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
        coordinatesText = TrailMakerOverlayBuilder.formatCoordinates(place.coordinate),
        address = placeCardAddress,
        preferredLegEnds = null,
        heightMeters = place.elevationMeters,
        placeId = place.id,
        placeSymbol = place.symbolKind
    )

    private fun buildPlaceCard(
        engine: TrailDraftEngine,
        droppedPin: TrailDraftDroppedPin?,
        selection: TrailDraftSelection?,
        placeCardAddress: String?
    ): TrailPlaceCardState? {
        val promise = engine.stopPromise(selection, droppedPin) ?: return null
        return when (selection) {
            null -> null
            TrailDraftSelection.DroppedPin -> droppedPin?.let { spot ->
                TrailPlaceCardState(
                    isDroppedPin = true,
                    waypointId = null,
                    role = null,
                    title = spot.name.ifBlank { "Dropped Pin" },
                    offersClosingLoop = promise.offersClosingLoop,
                    placementHint = promise.hint,
                    nameForStop = spot.name,
                    distanceAlongRouteMeters = null,
                    coordinate = spot.coordinate,
                    coordinatesText = TrailMakerOverlayBuilder.formatCoordinates(spot.coordinate),
                    address = placeCardAddress,
                    preferredLegEnds = spot.legEnds
                )
            }
            is TrailDraftSelection.Place -> engine.foundPlace(selection.placeId)?.let { place ->
                foundPlaceCard(place, promise, placeCardAddress)
            }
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
                        coordinatesText = TrailMakerOverlayBuilder.formatCoordinates(wp.coordinate),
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
 * order a hiker walking the line meets them, each saying whether the line passes it now.
 */
internal fun foundPlaceRows(engine: TrailDraftEngine, shownSymbols: Set<TrailPlaceSymbol>): List<TrailFoundPlaceRow> {
    val shown = engine.placesShown(shownSymbols)
    if (shown.isEmpty()) return emptyList()
    val passed = engine.placesOnTheLine(shownSymbols).mapTo(HashSet()) { it.id }
    return TrailPlaceOrder.ordered(shown, engine.routeCoordinates).map { row ->
        TrailFoundPlaceRow(
            id = row.id,
            name = row.place.name,
            symbol = row.place.symbolKind,
            isOnTheLine = row.id in passed
        )
    }
}
