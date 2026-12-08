package app.openhikes.core.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.StateFlow
import org.maplibre.compose.overlay.MapOverlayScope
import org.maplibre.spatialk.geojson.Position

private val PlaceMarkerSize = 44.dp
private val PlaceMarkerDotSize = 10.dp

/** Where the hole in the pin glyph sits, measured from the top of the marker. */
private val PlaceMarkerDotTop = 11.5.dp

/**
 * Fixed red for a looked-up place, the color hikers know a dropped map pin by. Like the location
 * dot's blue it is map content, so it reads the same on every map style.
 */
private val PlaceMarkerRed = Color(0xFFD93025)

/**
 * Pin standing on the place the hiker looked up, its tip on [MapPlaceMarker.coordinate]. TalkBack
 * reads the place's name. It is not a button: the place's sheet already holds what it offers.
 */
@Composable
internal fun MapOverlayScope.PlaceMarkerOverlay(placeMarkerState: StateFlow<MapPlaceMarker?>) {
    val marker by placeMarkerState.collectAsStateWithLifecycle()
    val current = marker ?: return
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .placedAt(
                position = Position(longitude = current.coordinate.longitude, latitude = current.coordinate.latitude),
                alignment = Alignment.BottomCenter
            )
            .size(PlaceMarkerSize)
            .semantics { contentDescription = current.title }
            .testTag(OpenHikesTestTags.MAP_PLACE_MARKER)
    ) {
        Box(
            modifier = Modifier
                .offset(y = PlaceMarkerDotTop)
                .size(PlaceMarkerDotSize)
                .background(Color.White, CircleShape)
        )
        Icon(
            painter = painterResource(OpenHikesIcons.Place),
            contentDescription = null,
            tint = PlaceMarkerRed,
            modifier = Modifier.size(PlaceMarkerSize)
        )
    }
}
