package app.openhikes.core.map

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.GeoCoordinate

/**
 * A single pin marking a place the hiker looked up, drawn on top of every route. [title] is what
 * TalkBack reads for the pin.
 */
@Immutable
data class MapPlaceMarker(val coordinate: GeoCoordinate, val title: String)
