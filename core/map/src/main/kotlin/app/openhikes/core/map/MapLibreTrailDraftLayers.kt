package app.openhikes.core.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.testing.TrailPhotoTestTags
import kotlinx.coroutines.flow.StateFlow
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.convertToColor
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.map.MapState
import org.maplibre.compose.overlay.MapOverlayScope
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.MaplibreComposable
import org.maplibre.spatialk.geojson.Position

private val DroppedPinColor = Color(0xFFD32F2F)
private const val ALTERNATIVE_WIDTH_DP = 6.0f
private const val ALTERNATIVE_OPACITY = 0.42f
internal const val TRAIL_DRAFT_LEG_BORDER_WIDTH_DP = 6.5f
internal const val TRAIL_DRAFT_LEG_BORDER_OPACITY = 0.9f
internal const val TRAIL_DRAFT_LEG_STROKE_WIDTH_DP = 4.0f
private const val PREVIEW_STROKE_WIDTH_DP = 3.0f
private const val SHORT_DASH_ON = 0.9
private const val SHORT_DASH_OFF = 2.0
private const val LONG_DASH_ON = 2.5
private const val LONG_DASH_OFF = 1.6

/** A leg still being routed: short ticks, in multiples of the leg's stroke width. */
internal val TRAIL_DRAFT_ROUTING_DASHES: List<Double> = listOf(SHORT_DASH_ON, SHORT_DASH_OFF)

/** A leg that was routed and came back straight: long dashes, in multiples of the stroke width. */
internal val TRAIL_DRAFT_DEGRADED_DASHES: List<Double> = listOf(LONG_DASH_ON, LONG_DASH_OFF)

private val BubbleMinHeight = 36.dp
private val BubblePaddingHorizontal = 10.dp
private val BubblePaddingVertical = 6.dp

internal data class TrailDraftLineBuckets(
    val alternatives: List<List<GeoCoordinate>>,
    val solid: List<List<GeoCoordinate>>,
    val routing: List<List<GeoCoordinate>>,
    val degraded: List<List<GeoCoordinate>>,
    val preview: List<GeoCoordinate> = emptyList()
)

/**
 * Draws the trail being drawn: its legs outlined as [outline] says, black over a map drawn light and
 * white over one drawn dark, its alternatives and the leg being previewed.
 */
@Composable
@MaplibreComposable
internal fun TrailDraftOverlayLayers(
    trailDraftOverlayState: StateFlow<MapTrailDraftOverlay?>,
    outline: MapLineOutline
) {
    val overlay by trailDraftOverlayState.collectAsStateWithLifecycle()
    val current = overlay ?: return
    val buckets = remember(current) { partitionDraftLines(current) }

    if (buckets.alternatives.isNotEmpty() && current.draggedPinIndex == null) {
        DraftLineLayer(
            id = "trail-draft-alternatives",
            segments = buckets.alternatives,
            color = TrailDraftAccentColor,
            widthDp = ALTERNATIVE_WIDTH_DP,
            opacity = ALTERNATIVE_OPACITY
        )
    }
    TrailDraftPrimaryLineLayers(current = current, buckets = buckets, outline = outline)
    if (buckets.preview.isNotEmpty()) {
        DraftLineLayer(
            id = "trail-draft-preview",
            segments = listOf(buckets.preview),
            color = TrailDraftAccentColor,
            widthDp = PREVIEW_STROKE_WIDTH_DP,
            dashPattern = listOf(SHORT_DASH_ON, SHORT_DASH_OFF)
        )
    }
}

@Composable
@MaplibreComposable
private fun TrailDraftPrimaryLineLayers(
    current: MapTrailDraftOverlay,
    buckets: TrailDraftLineBuckets,
    outline: MapLineOutline
) {
    val casings = remember(buckets, outline) { buildTrailDraftCasingPlans(buckets, outline) }
    for (casing in casings) {
        DraftLineLayer(
            id = casing.id,
            segments = casing.segments,
            color = casing.color,
            widthDp = casing.widthDp,
            opacity = casing.opacity,
            dashPattern = casing.dashPattern
        )
    }
    val showShading = current.draggedPinIndex == null &&
        current.legs.none { it.snap.isRouting } &&
        current.shadedStretches.isNotEmpty()
    if (buckets.solid.isNotEmpty()) {
        if (showShading) {
            TrailDraftShadedLayer(
                solidSegments = buckets.solid,
                shadedStretches = current.shadedStretches
            )
        } else {
            DraftLineLayer(
                id = "trail-draft-solid",
                segments = buckets.solid,
                color = TrailDraftAccentColor,
                widthDp = TRAIL_DRAFT_LEG_STROKE_WIDTH_DP
            )
        }
    }
    if (buckets.routing.isNotEmpty()) {
        DraftLineLayer(
            id = "trail-draft-routing",
            segments = buckets.routing,
            color = TrailDraftAccentColor,
            widthDp = TRAIL_DRAFT_LEG_STROKE_WIDTH_DP,
            dashPattern = TRAIL_DRAFT_ROUTING_DASHES
        )
    }
    if (buckets.degraded.isNotEmpty()) {
        DraftLineLayer(
            id = "trail-draft-degraded",
            segments = buckets.degraded,
            color = TrailDraftAccentColor,
            widthDp = TRAIL_DRAFT_LEG_STROKE_WIDTH_DP,
            dashPattern = TRAIL_DRAFT_DEGRADED_DASHES
        )
    }
}

@Composable
@MaplibreComposable
private fun TrailDraftShadedLayer(
    solidSegments: List<List<GeoCoordinate>>,
    shadedStretches: List<app.openhikes.core.model.RouteShadeStretch>
) {
    val baseTintHex = remember { colorToRgbHex(TrailDraftAccentColor) }
    val shadedData = remember(solidSegments, shadedStretches, baseTintHex) {
        buildPartitionedShadeFeatureCollection(
            walkedSegments = solidSegments,
            shadedStretches = shadedStretches,
            baseTintHex = baseTintHex,
            blendTransitions = true
        )
    }
    val shadedSource = rememberGeoJsonSource(data = shadedData)
    LineLayer(
        id = "trail-draft-solid",
        source = shadedSource,
        color = feature[SHADE_COLOR_PROPERTY].convertToColor(const(TrailDraftAccentColor)),
        width = const(TRAIL_DRAFT_LEG_STROKE_WIDTH_DP.dp),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round)
    )
}

/** One outline drawn under the trail being drawn's legs: settled, being routed, or come back straight. */
internal data class TrailDraftCasingPlan(
    val id: String,
    val segments: List<List<GeoCoordinate>>,
    val color: Color,
    val widthDp: Float,
    val opacity: Float,
    val dashPattern: List<Double>?
)

/**
 * The outlines under the trail being drawn's legs, in the color [outline] gives them: one solid
 * under the settled legs, and one under each kind of provisional leg dashed in phase with it, as the
 * iOS app outlines a dashed line. MapLibre measures a dash in widths of its own line, so the
 * casing's pattern is the leg's scaled to the wider casing: the same lengths on the ground, and,
 * with round caps on both, every dash outlined round its ends. A leg being routed keeps open gaps
 * between its ticks; a leg that came back straight has gaps narrower than its outline, which close
 * under it as they do on iOS, so its long dashes are split by the outline's color. One solid casing
 * under every leg drew a continuous line through all of those gaps, which once it turned black over
 * a light map made a leg still being routed read as settled, with only its green center dashed.
 */
internal fun buildTrailDraftCasingPlans(
    buckets: TrailDraftLineBuckets,
    outline: MapLineOutline
): List<TrailDraftCasingPlan> {
    val toCasingWidths = TRAIL_DRAFT_LEG_STROKE_WIDTH_DP.toDouble() / TRAIL_DRAFT_LEG_BORDER_WIDTH_DP
    return listOf(
        Triple("trail-draft-casing", buckets.solid, null),
        Triple("trail-draft-routing-casing", buckets.routing, TRAIL_DRAFT_ROUTING_DASHES),
        Triple("trail-draft-degraded-casing", buckets.degraded, TRAIL_DRAFT_DEGRADED_DASHES)
    ).filter { (_, segments, _) -> segments.isNotEmpty() }
        .map { (id, segments, legDashes) ->
            TrailDraftCasingPlan(
                id = id,
                segments = segments,
                color = outline.color,
                widthDp = TRAIL_DRAFT_LEG_BORDER_WIDTH_DP,
                opacity = TRAIL_DRAFT_LEG_BORDER_OPACITY,
                dashPattern = legDashes?.map { it * toCasingWidths }
            )
        }
}

internal fun partitionDraftLines(overlay: MapTrailDraftOverlay): TrailDraftLineBuckets {
    val alts = ArrayList<List<GeoCoordinate>>()
    val solid = ArrayList<List<GeoCoordinate>>()
    val routing = ArrayList<List<GeoCoordinate>>()
    val degraded = ArrayList<List<GeoCoordinate>>()

    overlay.legs.forEachIndexed { legIndex, leg ->
        val bent = overlay.bentLegEnds(legIndex)
        when {
            bent == null -> appendSettledDraftLeg(leg, routing, degraded, solid, alts)
            overlay.snapsToPaths -> routing.add(bent)
            else -> solid.add(bent)
        }
    }
    val preview = if (overlay.draggedPinIndex == null && overlay.previewCoordinates.size >= 2) {
        overlay.previewCoordinates
    } else {
        emptyList()
    }
    return TrailDraftLineBuckets(
        alternatives = alts,
        solid = solid,
        routing = routing,
        degraded = degraded,
        preview = preview
    )
}

private fun appendSettledDraftLeg(
    leg: MapTrailDraftLeg,
    routing: MutableList<List<GeoCoordinate>>,
    degraded: MutableList<List<GeoCoordinate>>,
    solid: MutableList<List<GeoCoordinate>>,
    alts: MutableList<List<GeoCoordinate>>
) {
    val coords = if (leg.coordinates.size >= 2) leg.coordinates else leg.ends.straightCoordinates
    when {
        leg.snap.isRouting -> routing.add(coords)
        leg.snap.isDegraded -> degraded.add(coords)
        else -> solid.add(coords)
    }
    for (alt in leg.alternatives) {
        if (alt.coordinates.size >= 2) alts.add(alt.coordinates)
    }
}

@Composable
@MaplibreComposable
private fun DraftLineLayer(
    id: String,
    segments: List<List<GeoCoordinate>>,
    color: Color,
    widthDp: Float,
    opacity: Float = 1f,
    dashPattern: List<Number>? = null
) {
    val data = remember(segments) { buildMultiLineFeatureCollection(segments) }
    val source = rememberGeoJsonSource(data = data)
    if (dashPattern != null) {
        LineLayer(
            id = id,
            source = source,
            color = const(color),
            width = const(widthDp.dp),
            opacity = const(opacity),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round),
            dasharray = const(dashPattern)
        )
    } else {
        LineLayer(
            id = id,
            source = source,
            color = const(color),
            width = const(widthDp.dp),
            opacity = const(opacity),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round)
        )
    }
}

@Composable
internal fun MapOverlayScope.TrailDraftInteractiveOverlay(
    tapOrder: MapTapOrder,
    mapState: MapState,
    trailDraftOverlayState: StateFlow<MapTrailDraftOverlay?>,
    interactionHandlerProvider: () -> TrailDraftMapInteractionHandler?
) {
    val overlay by trailDraftOverlayState.collectAsStateWithLifecycle()
    val current = overlay ?: return
    val currentHandlerProvider by rememberUpdatedState(interactionHandlerProvider)
    val currentOverlay by rememberUpdatedState(current)
    val density = LocalDensity.current
    val screenToCoord: (Offset) -> GeoCoordinate? = { offset -> draftScreenToCoordinate(mapState, density, offset) }

    TrailDraftLongPressDropSurface(
        screenToCoordinate = screenToCoord,
        metersPerDpAtLatitude = { lat -> mapState.metersPerDpAtLatitude(lat) ?: 1.0 },
        legsProvider = { currentOverlay.legs },
        handlerProvider = { currentHandlerProvider() }
    )

    if (current.draggedPinIndex == null) {
        current.routeTimeBubble?.let { bubble ->
            DraftTimeBubble(
                coordinate = bubble.coordinate,
                label = bubble.label,
                spokenDescription = bubble.spokenDescription,
                isPrimary = true,
                testTag = OpenHikesTestTags.TRAIL_DRAFT_ROUTE_TIME,
                onClick = null
            )
        }
        current.legs.forEach { leg ->
            leg.alternatives.forEach { alt ->
                DraftTimeBubble(
                    coordinate = alt.midpoint,
                    label = alt.formattedTime,
                    spokenDescription = alt.spokenDescription,
                    isPrimary = false,
                    testTag = OpenHikesTestTags.TRAIL_DRAFT_ALTERNATIVE_TIME,
                    onClick = {
                        tapOrder.onMarkerTapped()
                        currentHandlerProvider()?.onChooseAlternative(alt.legIndex, alt.alternativeIndex)
                    }
                )
            }
        }
    }
    current.droppedPin?.let { spot ->
        DraftDroppedPinMarker(spot.coordinate) {
            tapOrder.onMarkerTapped()
            currentHandlerProvider()?.onTapDroppedPin()
        }
    }
}

/**
 * The Wikimedia Commons photos *Search This Area* found near the drawing, laid before the found
 * places and the stops so either is drawn over a photo beside it and takes a tap where they
 * overlap. A photo hidden that way is one zoom away; a hidden stop could not be dragged.
 */
@Composable
internal fun MapOverlayScope.TrailDraftPhotoPinsOverlay(
    tapOrder: MapTapOrder,
    trailDraftOverlayState: StateFlow<MapTrailDraftOverlay?>,
    interactionHandlerProvider: () -> TrailDraftMapInteractionHandler?
) {
    val overlay by trailDraftOverlayState.collectAsStateWithLifecycle()
    val pins = overlay?.photoPins.orEmpty()
    if (pins.isEmpty()) return
    val currentHandlerProvider by rememberUpdatedState(interactionHandlerProvider)
    pins.forEach { pin ->
        key(pin.groupId) {
            CommonsPhotoPinMarker(
                item = pin,
                testTag = if (pin.isGroup) {
                    TrailPhotoTestTags.TRAIL_DRAFT_PHOTO_GROUP
                } else {
                    TrailPhotoTestTags.TRAIL_DRAFT_PHOTO_PIN
                },
                onClick = {
                    tapOrder.onMarkerTapped()
                    currentHandlerProvider()?.onTapPhotoPin(pin.groupId)
                }
            )
        }
    }
}

/**
 * The drawing's numbered stop pins, laid after the place pins a search found so a stop is never
 * covered by a place beside it, and a tap where the two overlap opens the stop.
 */
@Composable
internal fun MapOverlayScope.TrailDraftStopPinsOverlay(
    tapOrder: MapTapOrder,
    mapState: MapState,
    trailDraftOverlayState: StateFlow<MapTrailDraftOverlay?>,
    interactionHandlerProvider: () -> TrailDraftMapInteractionHandler?,
    onPanLockChanged: (Boolean) -> Unit
) {
    val overlay by trailDraftOverlayState.collectAsStateWithLifecycle()
    val current = overlay ?: return
    val currentHandlerProvider by rememberUpdatedState(interactionHandlerProvider)
    val currentOnPanLockChanged by rememberUpdatedState(onPanLockChanged)
    val density = LocalDensity.current
    val screenToCoord: (Offset) -> GeoCoordinate? = { offset -> draftScreenToCoordinate(mapState, density, offset) }
    current.pins.forEach { pin ->
        val coord = current.draggedCoordinate?.takeIf { current.draggedPinIndex == pin.index } ?: pin.coordinate
        DraftStopPinSurface(
            pin = pin,
            onMarkerTapped = tapOrder::onMarkerTapped,
            screenToCoordinate = screenToCoord,
            handlerProvider = { currentHandlerProvider() },
            onPanLockChanged = { currentOnPanLockChanged(it) },
            modifier = Modifier.placedAt(Position(coord.longitude, coord.latitude), Alignment.Center)
        )
    }
}

@Composable
private fun MapOverlayScope.DraftTimeBubble(
    coordinate: GeoCoordinate,
    label: String,
    spokenDescription: String,
    isPrimary: Boolean,
    testTag: String,
    onClick: (() -> Unit)?
) {
    val containerColor = if (isPrimary) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = if (isPrimary) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val placedModifier = Modifier
        .placedAt(Position(longitude = coordinate.longitude, latitude = coordinate.latitude), Alignment.Center)
        .defaultMinSize(minHeight = BubbleMinHeight)
        .semantics {
            contentDescription = spokenDescription
            if (onClick != null) role = Role.Button
        }
        .testTag(testTag)
    if (onClick != null) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = containerColor,
            contentColor = contentColor,
            shadowElevation = TrailDraftPinShadowElevation,
            modifier = placedModifier
        ) {
            BubbleLabel(label)
        }
    } else {
        Surface(
            shape = CircleShape,
            color = containerColor,
            contentColor = contentColor,
            shadowElevation = TrailDraftPinShadowElevation,
            modifier = placedModifier
        ) {
            BubbleLabel(label)
        }
    }
}

@Composable
private fun BubbleLabel(label: String) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.padding(horizontal = BubblePaddingHorizontal, vertical = BubblePaddingVertical)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun MapOverlayScope.DraftDroppedPinMarker(coordinate: GeoCoordinate, onClick: () -> Unit) {
    val description = stringResource(R.string.trail_draft_dropped_pin_description)
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color.Transparent,
        modifier = Modifier
            .placedAt(Position(longitude = coordinate.longitude, latitude = coordinate.latitude), Alignment.Center)
            .size(TrailDraftPinTouchTargetSize)
            .semantics { contentDescription = description }
            .testTag(OpenHikesTestTags.TRAIL_DRAFT_DROPPED_PIN)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Surface(
                color = DroppedPinColor,
                shape = CircleShape,
                border = BorderStroke(TrailDraftPinBorderWidth, TrailDraftPinBorderColor),
                shadowElevation = TrailDraftPinShadowElevation,
                modifier = Modifier.size(TrailDraftPinVisualDiameter)
            ) {}
        }
    }
}

@Composable
internal fun TrailDrawingOverlay(mapState: MapState, handlerProvider: () -> TrailDraftMapInteractionHandler?) {
    val density = LocalDensity.current
    TrailDrawingSurface(
        project = { draftScreenToCoordinate(mapState, density, it) },
        metersPerDp = { mapState.metersPerDpAtLatitude(it) },
        onStroke = { handlerProvider()?.onStroke(it) }
    )
}

private fun draftScreenToCoordinate(mapState: MapState, density: Density, offset: Offset): GeoCoordinate? {
    val dpOffset = with(density) { DpOffset(offset.x.toDp(), offset.y.toDp()) }
    return mapState.positionFromScreenLocation(dpOffset)?.toGeoCoordinateOrNull()
}
