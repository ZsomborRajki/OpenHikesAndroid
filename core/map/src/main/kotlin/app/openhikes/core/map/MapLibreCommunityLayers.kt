package app.openhikes.core.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.plus
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.data.PhotoBitmapDecoder
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.overlay.MapOverlayScope
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.MaplibreComposable
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Position

private const val FADED_COMMUNITY_OPACITY = 0.4f
private const val PREVIEWED_COMMUNITY_OPACITY = 1.0f
private val FadedRouteWidth = 3.5.dp
private val FadedBorderWidth = 5.8.dp
private val PreviewedRouteWidth = 5.0.dp
private val PreviewedBorderWidth = 7.4.dp
private val PinTouchTarget = 48.dp
private val TrailPinDiameter = 32.dp
private val TrailPinIconSize = 18.dp
private val AreaPhotoPinSize = 44.dp
private val AreaPhotoCorner = 10.dp
private val PinBorderWidth = 2.dp
private val PinElevation = 4.dp
private val BadgeOffset = 4.dp
private val BadgeHorizontalPadding = 5.dp
private val BadgeVerticalPadding = 1.dp

/**
 * How a shared hike's line is drawn: its own tint, outlined as the map says for a line nobody
 * picked a border for, and faded with its outline unless it is the one previewed. Not in the
 * hiker's own border, which belongs to their routes as their tint does; and faded together, since an
 * opaque outline round a faded line would be the one part of it drawn at full strength.
 */
@Immutable
internal data class CommunityRouteRenderPlan(
    val lineColor: Color,
    val lineWidth: Dp,
    val borderColor: Color,
    val borderWidth: Dp,
    val opacity: Float
)

internal fun buildCommunityRouteRenderPlan(
    route: MapCommunityRouteItem,
    outline: MapLineOutline,
    fallbackTint: Color
): CommunityRouteRenderPlan = CommunityRouteRenderPlan(
    lineColor = parseHexColorOrDefault(route.tintHex, fallbackTint),
    lineWidth = if (route.isPreviewed) PreviewedRouteWidth else FadedRouteWidth,
    borderColor = outline.color,
    borderWidth = if (route.isPreviewed) PreviewedBorderWidth else FadedBorderWidth,
    opacity = if (route.isPreviewed) PREVIEWED_COMMUNITY_OPACITY else FADED_COMMUNITY_OPACITY
)

/**
 * Renders faded nearby Community trail polylines underneath the hiker's own library lines.
 */
@Composable
@MaplibreComposable
internal fun CommunityFadedRouteLayers(
    communityOverlayState: StateFlow<MapCommunityOverlay?>,
    outline: MapLineOutline
) {
    val overlay by communityOverlayState.collectAsStateWithLifecycle()
    val faded = remember(overlay) { overlay?.routes?.filterNot { it.isPreviewed }.orEmpty() }
    CommunityRoutesLayerGroup(routes = faded, outline = outline, idPrefix = "community-faded")
}

/**
 * Renders the currently open previewed Community trail polyline at full strength above library
 * lines and underneath any selected user hike.
 */
@Composable
@MaplibreComposable
internal fun CommunityPreviewedRouteLayers(
    communityOverlayState: StateFlow<MapCommunityOverlay?>,
    outline: MapLineOutline
) {
    val overlay by communityOverlayState.collectAsStateWithLifecycle()
    val previewed = remember(overlay) { overlay?.routes?.filter { it.isPreviewed }.orEmpty() }
    CommunityRoutesLayerGroup(routes = previewed, outline = outline, idPrefix = "community-preview")
}

@Composable
@MaplibreComposable
private fun CommunityRoutesLayerGroup(routes: List<MapCommunityRouteItem>, outline: MapLineOutline, idPrefix: String) {
    val fallbackTint = MaterialTheme.colorScheme.primary
    routes.forEach { route ->
        if (route.coordinates.size >= 2) {
            key("$idPrefix-${route.listingId}-${route.isPreviewed}") {
                val positions = remember(route.coordinates) {
                    route.coordinates.map { Position(longitude = it.longitude, latitude = it.latitude) }
                }
                val featureCollection = remember(positions) {
                    FeatureCollection<LineString, JsonObject?>(
                        listOf(Feature(geometry = LineString(positions), properties = null))
                    )
                }
                val source = rememberGeoJsonSource(data = GeoJsonData.Features(featureCollection))
                val plan = buildCommunityRouteRenderPlan(route, outline, fallbackTint)
                LineLayer(
                    id = "$idPrefix-border-${route.listingId}",
                    source = source,
                    color = const(plan.borderColor),
                    width = const(plan.borderWidth),
                    opacity = const(plan.opacity),
                    cap = const(LineCap.Round),
                    join = const(LineJoin.Round)
                )
                LineLayer(
                    id = "$idPrefix-line-${route.listingId}",
                    source = source,
                    color = const(plan.lineColor),
                    width = const(plan.lineWidth),
                    opacity = const(plan.opacity),
                    cap = const(LineCap.Round),
                    join = const(LineJoin.Round)
                )
            }
        }
    }
}

/**
 * Renders interactive Community area Wikimedia Commons photo pins (lower visual priority) and
 * trailhead signpost markers (higher priority) inside [MapOverlayScope].
 */
@Composable
internal fun MapOverlayScope.CommunityInteractiveOverlay(
    tapOrder: MapTapOrder,
    communityOverlayState: StateFlow<MapCommunityOverlay?>,
    interactionHandlerProvider: () -> CommunityMapInteractionHandler?,
    viewportPadding: PaddingValues,
    cameraFocusPadding: PaddingValues,
    sheetTopProvider: () -> Float
) {
    val overlay by communityOverlayState.collectAsStateWithLifecycle()
    val current = overlay?.takeIf { it.hasVisibleContent } ?: return
    val usablePadding = remember(viewportPadding, cameraFocusPadding) { viewportPadding + cameraFocusPadding }
    CommunityPins(tapOrder, current, interactionHandlerProvider, usablePadding, sheetTopProvider) { coordinate ->
        Modifier.placedAt(Position(coordinate.longitude, coordinate.latitude), Alignment.Center)
    }
}

@Composable
internal fun CommunityPins(
    tapOrder: MapTapOrder,
    overlay: MapCommunityOverlay,
    interactionHandlerProvider: () -> CommunityMapInteractionHandler?,
    usablePadding: PaddingValues,
    sheetTopProvider: () -> Float,
    placement: (GeoCoordinate) -> Modifier
) {
    val currentHandlerProvider by rememberUpdatedState(interactionHandlerProvider)
    val targets = remember { MapMarkerTargets() }
    TrackSheetTop(targets, sheetTopProvider)
    overlay.areaPhotoGroups.forEachIndexed { index, group ->
        key(group.groupId) {
            val tag = if (group.isGroup) {
                OpenHikesTestTags.COMMUNITY_COMMONS_PHOTO_GROUP
            } else {
                OpenHikesTestTags.COMMUNITY_COMMONS_PHOTO_PIN
            }
            CommonsPhotoPinMarker(
                item = group,
                modifier = placement(group.coordinate)
                    .size(PinTouchTarget)
                    .testTag(tag)
                    .accessibleMapMarker(targets, index, usablePadding, group.spokenLabel),
                onClick = {
                    tapOrder.onMarkerTapped()
                    currentHandlerProvider()?.onTapAreaPhotoPin(group.groupId)
                }
            )
        }
    }

    // Signposts draw above photos, so they win when the targets overlap.
    overlay.pins.forEachIndexed { index, pin ->
        key(pin.listingId) {
            CommunityTrailPinMarker(
                item = pin,
                modifier = placement(pin.coordinate)
                    .size(PinTouchTarget)
                    .testTag(OpenHikesTestTags.COMMUNITY_HIKE_PIN)
                    .accessibleMapMarker(targets, overlay.areaPhotoGroups.size + index, usablePadding, pin.spokenLabel),
                onClick = {
                    tapOrder.onMarkerTapped()
                    currentHandlerProvider()?.onTapCommunityPin(pin.listingId)
                }
            )
        }
    }
}

@Composable
private fun CommunityTrailPinMarker(
    item: MapCommunityPinItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pinColor = parseHexColorOrDefault(item.tintHex, MaterialTheme.colorScheme.primary)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.clickable(role = Role.Button, onClick = onClick)
    ) {
        Surface(
            color = pinColor,
            contentColor = Color.White,
            shape = CircleShape,
            border = BorderStroke(PinBorderWidth, Color.White),
            shadowElevation = PinElevation,
            modifier = Modifier.size(TrailPinDiameter)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(if (item.isImported) OpenHikesIcons.Check else OpenHikesIcons.Explore),
                    contentDescription = null,
                    modifier = Modifier.size(TrailPinIconSize)
                )
            }
        }
    }
}

/**
 * A Wikimedia Commons photo's map pin: its thumbnail, with a count when several photos stand at
 * one spot. The thumbnail is decoded at the pin's own size, so a map with dozens of photo pins
 * holds dozens of small bitmaps rather than full thumbnails, and only while the pin is shown.
 */
@Composable
internal fun MapOverlayScope.CommonsPhotoPinMarker(item: MapCommonsPhotoPinItem, testTag: String, onClick: () -> Unit) {
    CommonsPhotoPinMarker(
        item = item,
        modifier = Modifier.placedAt(Position(item.coordinate.longitude, item.coordinate.latitude), Alignment.Center)
            .size(PinTouchTarget)
            .testTag(testTag)
            .semantics { contentDescription = item.spokenLabel },
        onClick = onClick
    )
}

@Composable
private fun CommonsPhotoPinMarker(
    item: MapCommonsPhotoPinItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val thumbnail = rememberDecodedLocalFileBitmap(
        path = item.coverFilePath,
        maxEdgePx = with(LocalDensity.current) { AreaPhotoPinSize.roundToPx() }
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.clickable(role = Role.Button, onClick = onClick)
    ) {
        AreaCommonsPhotoThumbnail(thumbnail = thumbnail)
        if (item.isGroup) {
            AreaCommonsPhotoGroupBadge(
                count = item.count,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = BadgeOffset, y = -BadgeOffset)
            )
        }
    }
}

@Composable
private fun AreaCommonsPhotoThumbnail(thumbnail: ImageBitmap?) {
    Surface(
        shape = RoundedCornerShape(AreaPhotoCorner),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(PinBorderWidth, Color.White),
        shadowElevation = PinElevation,
        modifier = Modifier.size(AreaPhotoPinSize)
    ) {
        if (thumbnail != null) {
            Image(
                bitmap = thumbnail,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.clip(RoundedCornerShape(AreaPhotoCorner))
            )
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.background(MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Photo),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(TrailPinIconSize)
                )
            }
        }
    }
}

@Composable
private fun AreaCommonsPhotoGroupBadge(count: Int, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        shape = CircleShape,
        modifier = modifier
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(
                horizontal = BadgeHorizontalPadding,
                vertical = BadgeVerticalPadding
            )
        )
    }
}

@Suppress("InjectDispatcher")
@Composable
private fun rememberDecodedLocalFileBitmap(path: String?, maxEdgePx: Int): ImageBitmap? {
    val state by produceState<ImageBitmap?>(initialValue = null, key1 = path, key2 = maxEdgePx) {
        value = if (path.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                val bytes = runCatching { File(path).takeIf(File::isFile)?.readBytes() }.getOrNull()
                bytes?.let { PhotoBitmapDecoder.decodeUprightBitmap(it, maxEdgePx)?.asImageBitmap() }
            }
        }
    }
    return state
}
