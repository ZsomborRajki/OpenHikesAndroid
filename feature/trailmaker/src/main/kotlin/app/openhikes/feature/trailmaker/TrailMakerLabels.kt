package app.openhikes.feature.trailmaker

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailStopPlacementHint
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailTravelMode

@Composable
internal fun stopRoleLabel(role: TrailStopRole): String = when (role) {
    TrailStopRole.Start -> stringResource(R.string.trail_stop_start)
    TrailStopRole.End -> stringResource(R.string.trail_stop_destination)
    is TrailStopRole.Stop -> stringResource(R.string.trail_stop_numbered, role.number)
}

@Composable
internal fun travelModeLabel(mode: TrailTravelMode): String = when (mode) {
    TrailTravelMode.HIKING -> stringResource(R.string.trail_mode_hiking)
    TrailTravelMode.WALKING -> stringResource(R.string.trail_mode_walking)
    TrailTravelMode.CYCLING -> stringResource(R.string.trail_mode_cycling)
    TrailTravelMode.DRIVING -> stringResource(R.string.trail_mode_driving)
}

internal fun travelModeIcon(mode: TrailTravelMode): Int = when (mode) {
    TrailTravelMode.HIKING -> OpenHikesIcons.Hiking
    TrailTravelMode.WALKING -> OpenHikesIcons.DirectionsWalk
    TrailTravelMode.CYCLING -> OpenHikesIcons.DirectionsBike
    TrailTravelMode.DRIVING -> OpenHikesIcons.DirectionsCar
}

@Composable
internal fun legNoticeText(snap: TrailLegSnap): String? = when (snap) {
    TrailLegSnap.Freehand, TrailLegSnap.Snapped -> null
    TrailLegSnap.Routing -> stringResource(R.string.trail_notice_routing)
    is TrailLegSnap.Unmapped -> when (snap.gap) {
        TrailLegGap.NO_PATH_BETWEEN -> stringResource(R.string.trail_notice_no_path)
        TrailLegGap.TOO_FAR_APART -> stringResource(R.string.trail_notice_too_far)
        TrailLegGap.UNSUPPORTED_MODE -> stringResource(R.string.trail_notice_mode_unsupported)
        TrailLegGap.ENDPOINT_OFF_NETWORK -> stringResource(R.string.trail_notice_off_network)
    }
    is TrailLegSnap.Refused -> when (snap.outage) {
        TrailLegOutage.OFFLINE -> stringResource(R.string.trail_notice_offline)
        TrailLegOutage.RATE_LIMITED -> stringResource(R.string.trail_notice_rate_limited)
        TrailLegOutage.UNAVAILABLE -> stringResource(R.string.trail_notice_unavailable)
    }
}

/**
 * The notice one leg carries in its own row. A travel mode the app cannot route makes every leg
 * straight for the same reason, so the sheet says that once under the stops and no row repeats it,
 * to the eye or to TalkBack.
 */
@Composable
internal fun legRowNoticeText(snap: TrailLegSnap): String? =
    if (snap == TrailLegSnap.Unmapped(TrailLegGap.UNSUPPORTED_MODE)) null else legNoticeText(snap)

@Composable
internal fun buildStopSubtitle(isNamed: Boolean, roleLabel: String, distanceText: String?): String? {
    val along = distanceText?.let { stringResource(R.string.trail_stop_along_route, it) }
    val parts = listOfNotNull(if (isNamed) roleLabel else null, along)
    return if (parts.isEmpty()) null else parts.joinToString(" · ")
}

@Composable
internal fun placeCardPlacementHintText(hint: TrailStopPlacementHint): String = when (hint) {
    is TrailStopPlacementHint.End -> stringResource(
        if (hint.beforeReturnLeg) R.string.trail_place_before_return else R.string.trail_place_new_end
    )
    is TrailStopPlacementHint.Between -> stringResource(
        R.string.trail_place_between,
        stopRoleLabel(hint.fromRole),
        stopRoleLabel(hint.toRole)
    )
}

@Composable
internal fun placeCardHeaderPlacementText(hint: TrailStopPlacementHint, offersClosingLoop: Boolean): String {
    val base = placeCardPlacementHintText(hint)
    return if (offersClosingLoop) stringResource(R.string.trail_place_add_stop_hint, base) else base
}
