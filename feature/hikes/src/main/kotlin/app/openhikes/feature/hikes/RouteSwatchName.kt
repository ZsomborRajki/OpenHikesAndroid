package app.openhikes.feature.hikes

import androidx.annotation.StringRes
import app.openhikes.core.model.RouteTint

@StringRes
internal fun RouteTint.Swatch.nameResource(): Int = when (this) {
    RouteTint.Swatch.GREEN -> R.string.route_style_color_green
    RouteTint.Swatch.ORANGE -> R.string.route_style_color_orange
    RouteTint.Swatch.BLUE -> R.string.route_style_color_blue
    RouteTint.Swatch.RED -> R.string.route_style_color_red
    RouteTint.Swatch.AMBER -> R.string.route_style_color_amber
    RouteTint.Swatch.PURPLE -> R.string.route_style_color_purple
    RouteTint.Swatch.TEAL -> R.string.route_style_color_teal
    RouteTint.Swatch.INDIGO -> R.string.route_style_color_indigo
}
