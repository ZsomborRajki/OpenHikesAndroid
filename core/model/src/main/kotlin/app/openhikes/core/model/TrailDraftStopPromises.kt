package app.openhikes.core.model

/**
 * What a stop made from the card selected now would be: where it goes, how the card says so, whether
 * it closes the loop instead, and the line it would draw ([TrailDraftStopPromise]). A dropped pin or
 * a found place or photo goes where [TrailDraftEngine.placement] puts it; a placed stop only offers to
 * close the loop from the start. A photo is held beside the drawing, so its spot comes as
 * [photoSpot]: where the camera stood, the spot a hiker walks to for the view.
 */
fun TrailDraftEngine.stopPromise(
    selection: TrailDraftSelection?,
    droppedPin: TrailDraftDroppedPin?,
    onLineWithinMeters: Double? = null,
    photoSpot: GeoCoordinate? = null
): TrailDraftStopPromise? = when (selection) {
    null -> null
    TrailDraftSelection.DroppedPin -> droppedPin?.let { spot ->
        spotPromise(spot.coordinate, spot.legEnds, onLineWithinMeters)
    }
    // A place is split into the leg it stands beside, as iOS does: one within reach of the line
    // is a stop on the way rather than a new end.
    is TrailDraftSelection.Place -> foundPlace(selection.placeId)?.let { place ->
        spotPromise(place.coordinate, legEnds = null, onLineWithinMeters = TrailDraftEngine.PLACE_ON_LINE_METERS)
    }
    is TrailDraftSelection.Photo -> photoSpot?.let { spot ->
        spotPromise(spot, legEnds = null, onLineWithinMeters = TrailDraftEngine.PLACE_ON_LINE_METERS)
    }
    is TrailDraftSelection.Stop -> waypoints.indexOfFirst { it.id == selection.waypointId }
        .takeIf { it >= 0 }
        ?.let { index ->
            val closes = index == 0 && offersReturnToStart
            TrailDraftStopPromise(
                placement = null,
                hint = null,
                offersClosingLoop = closes,
                previewCoordinates = if (closes) returnPreviewCoordinates else emptyList()
            )
        }
}

private fun TrailDraftEngine.spotPromise(
    coordinate: GeoCoordinate,
    legEnds: TrailLegEnds?,
    onLineWithinMeters: Double?
): TrailDraftStopPromise {
    val resolvedPlacement = placement(
        coordinate = coordinate,
        preferredLegEnds = legEnds,
        onLineWithinMeters = onLineWithinMeters
    )
    val closes = closesLoop(coordinate)
    return TrailDraftStopPromise(
        placement = resolvedPlacement,
        hint = placementHint(resolvedPlacement),
        offersClosingLoop = closes,
        previewCoordinates = if (closes) {
            returnPreviewCoordinates
        } else {
            previewCoordinates(resolvedPlacement, coordinate)
        }
    )
}
