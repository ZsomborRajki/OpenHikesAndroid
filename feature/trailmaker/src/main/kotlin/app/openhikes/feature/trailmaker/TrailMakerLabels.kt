package app.openhikes.feature.trailmaker

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailStopPlacementHint
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.ui.R as CoreUiR

@Composable
internal fun stopRoleLabel(role: TrailStopRole): String = when (role) {
    TrailStopRole.Start -> stringResource(R.string.trail_stop_start)
    TrailStopRole.End -> stringResource(R.string.trail_stop_destination)
    is TrailStopRole.Stop -> stringResource(R.string.trail_stop_numbered, role.number)
}

/**
 * The word TalkBack says for a travel mode. Every mode keeps its word and its symbol
 * ([travelModeIcon]), offered or not, so offering Cycling or Driving again needs no new copy in
 * any language; the selector shows only [TrailTravelMode.offered].
 */
@Composable
internal fun travelModeLabel(mode: TrailTravelMode): String = when (mode) {
    TrailTravelMode.HIKING -> stringResource(R.string.trail_mode_hiking)
    TrailTravelMode.WALKING -> stringResource(R.string.trail_mode_walking)
    TrailTravelMode.CYCLING -> stringResource(R.string.trail_mode_cycling)
    TrailTravelMode.DRIVING -> stringResource(R.string.trail_mode_driving)
}

/**
 * The symbol a travel mode is drawn by. No two offered modes may share a drawing
 * (`TrailTravelModeIconTest`): Hiking draws the hiker with a pole, not the shared
 * [OpenHikesIcons.Hiking], which is still the same walking figure as Walking's.
 */
internal fun travelModeIcon(mode: TrailTravelMode): Int = when (mode) {
    TrailTravelMode.HIKING -> OpenHikesIcons.HikerWithPole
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
        TrailLegGap.ENDPOINT_OFF_NETWORK -> stringResource(R.string.trail_notice_off_network)
    }
    is TrailLegSnap.Refused -> when (snap.outage) {
        TrailLegOutage.OFFLINE -> stringResource(R.string.trail_notice_offline)
        TrailLegOutage.DATA_SAVER -> stringResource(R.string.trail_notice_data_saver)
        TrailLegOutage.RATE_LIMITED -> stringResource(R.string.trail_notice_rate_limited)
        TrailLegOutage.UNAVAILABLE -> stringResource(R.string.trail_notice_unavailable)
    }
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

/** Why a stop search has no places to show, telling a name nobody knows from a search nobody answered. */
@StringRes
internal fun stopSearchFailureText(reason: MapSearchFailureReason): Int = when (reason) {
    MapSearchFailureReason.NO_RESULTS -> R.string.trail_search_failed
    MapSearchFailureReason.OFFLINE -> R.string.trail_search_offline
    MapSearchFailureReason.DATA_SAVER -> CoreUiR.string.place_search_data_saver
    MapSearchFailureReason.THROTTLED -> R.string.trail_search_busy
    MapSearchFailureReason.UNAVAILABLE -> R.string.trail_search_unavailable
}
