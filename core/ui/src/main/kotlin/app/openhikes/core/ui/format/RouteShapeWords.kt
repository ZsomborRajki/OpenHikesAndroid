package app.openhikes.core.ui.format

import androidx.annotation.StringRes
import app.openhikes.core.model.RouteShape
import app.openhikes.core.ui.R

/** What kind of line a route is, in the words a hike's details and a community trail share. */
@get:StringRes
val RouteShape.label: Int
    get() = when (this) {
        RouteShape.LOOP -> R.string.route_shape_loop
        RouteShape.OUT_AND_BACK -> R.string.route_shape_out_and_back
        RouteShape.POINT_TO_POINT -> R.string.route_shape_point_to_point
    }
