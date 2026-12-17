package app.openhikes.feature.walks

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.WalkShareWidget

/** The boxes a share card can carry: what each is called and shown as, and which a card offers. */
internal object WalkShareBoxes {
    /** What a box is called, in the Layout menu and to TalkBack. */
    @StringRes
    fun boxNameRes(widget: WalkShareWidget): Int = when (widget) {
        WalkShareWidget.STATS -> R.string.walk_share_figures_label
        WalkShareWidget.ROUTE -> R.string.walk_share_box_route_label
        WalkShareWidget.ELEVATION -> R.string.walk_share_box_elevation_label
    }

    @DrawableRes
    fun boxIconRes(widget: WalkShareWidget): Int = when (widget) {
        WalkShareWidget.STATS -> OpenHikesIcons.FormatListBulleted
        WalkShareWidget.ROUTE -> OpenHikesIcons.Route
        WalkShareWidget.ELEVATION -> OpenHikesIcons.Landscape
    }

    /**
     * The boxes with something to draw on a card: the figures always, the route where there is a
     * trail and no map drawing it already, and the profile where the trail has heights.
     */
    fun availableBoxes(hasRoute: Boolean, hasElevation: Boolean): Set<WalkShareWidget> = buildSet {
        add(WalkShareWidget.STATS)
        if (hasRoute) add(WalkShareWidget.ROUTE)
        if (hasElevation) add(WalkShareWidget.ELEVATION)
    }
}
