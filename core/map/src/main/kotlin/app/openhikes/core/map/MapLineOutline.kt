package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import app.openhikes.core.model.RouteBorder

/*
 * The outline of every line whose border the app picks: the shared hikes', the hiker's library, the
 * trail being drawn, a recording's, and a hike's own until its owner picks a border. Each is
 * outlined so that it reads against the map under it, and the map decides the color: black over a
 * map drawn light, white over one drawn dark (RouteBorder.mapDefaultHex), as the iOS app draws them.
 *
 * They were black whatever the map, and the trail being drawn white. Over OpenHikes Dark and
 * OpenHikes Terrain Dark that black is all but the map's own color, so the lines looked as if they
 * had no outline at all, and a hike nobody picked a border for lost its outline as it was selected.
 * A border the hiker did pick stays as it is on every map, black included: that color is theirs, as
 * the line's tint is.
 *
 * The color is read from the drawn map's chrome (MapBackdrop), as the Offline Maps country outlines
 * read theirs, never from the phone's theme: a dark phone over the light OpenHikes map still wants
 * black. MapLibreTrailMapRenderer resolves it once for the map and hands it to every line layer, so
 * choosing another map restyles the lines already drawn without touching their sources.
 */

/**
 * The outline the map gives a line, for a map drawn dark when [mapIsDark].
 */
@Immutable
internal data class MapLineOutline(val mapIsDark: Boolean) {
    /** The outline of a line nobody picked one for, as this map draws it. */
    val color: Color = parseHexColorOrDefault(RouteBorder.mapDefaultHex(mapIsDark), Color.Black)

    /**
     * The outline of a line whose owner stored [borderHex]: theirs where they picked one, this
     * map's where they did not (or what they stored cannot be read), and none where they faded it
     * out.
     */
    fun borderFor(borderHex: String): Color? = if (RouteBorder.isVisible(borderHex)) {
        parseHexColorOrDefault(RouteBorder.resolvedBorderHex(borderHex, mapIsDark), color)
    } else {
        null
    }

    companion object {
        val OverLightMap: MapLineOutline = MapLineOutline(mapIsDark = false)
        val OverDarkMap: MapLineOutline = MapLineOutline(mapIsDark = true)

        fun over(mapIsDark: Boolean): MapLineOutline = if (mapIsDark) OverDarkMap else OverLightMap
    }
}

/** The outline this map gives the lines drawn over it now. */
@Composable
@ReadOnlyComposable
internal fun MapBackdrop.lineOutline(): MapLineOutline = MapLineOutline.over(isDrawnDark())
