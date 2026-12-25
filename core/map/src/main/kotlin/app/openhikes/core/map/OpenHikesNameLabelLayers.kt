package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.openhikes.core.common.vectortile.OpenHikesAddressLabelComposer
import app.openhikes.core.common.vectortile.OpenHikesIconTurn
import app.openhikes.core.common.vectortile.OpenHikesLabelCategory
import app.openhikes.core.common.vectortile.OpenHikesLabelTileComposer
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.MapNameLanguage
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.all
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.convertToColor
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.lt
import org.maplibre.compose.expressions.dsl.lte
import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.expressions.dsl.textOffset
import org.maplibre.compose.expressions.dsl.textVariableAnchorOffset
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.ColorValue
import org.maplibre.compose.expressions.value.ListValue
import org.maplibre.compose.expressions.value.NumberValue
import org.maplibre.compose.expressions.value.StringValue
import org.maplibre.compose.expressions.value.SymbolAnchor
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.CustomVectorTileSource
import org.maplibre.compose.sources.CustomVectorTileSourceOptions
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.sources.VectorTileProvider
import org.maplibre.compose.sources.rememberCustomVectorTileSource
import org.maplibre.compose.util.DpPadding
import org.maplibre.compose.util.MaplibreComposable

private const val LABELS_MIN_ZOOM = 2
internal const val LABEL_HALO_WIDTH_DP = 1.5f
internal const val LABEL_HALO_BLUR_DP = 0.5f
private const val LABEL_PADDING_DP = 3f
private const val LABEL_MAX_WIDTH_EM = 7f
private const val LABEL_LINE_HEIGHT_EM = 1.1f

/** How far under its point a landmark's name starts: clear of the icon drawn on the point. */
private const val LANDMARK_OFFSET_EM = 1.2f

private const val SIZE_ZOOM_LOW = 6
private const val SIZE_ZOOM_MID = 11
private const val SIZE_ZOOM_HIGH = 15

/**
 * The names' looks, by [OpenHikesLabelCategory]: the faces they are set in, their sizes at three
 * zooms (in `sp`, so the names grow with the phone's font size), and which ink they take.
 */
internal object OpenHikesLabelStyle {
    private fun keys(vararg categories: OpenHikesLabelCategory): List<String> = categories.map { it.key }

    val MAJOR_PLACES = keys(OpenHikesLabelCategory.COUNTRY, OpenHikesLabelCategory.CITY, OpenHikesLabelCategory.TOWN)
    val PLACES = keys(OpenHikesLabelCategory.REGION, OpenHikesLabelCategory.VILLAGE)
    val MINOR_PLACES = keys(
        OpenHikesLabelCategory.SUBURB,
        OpenHikesLabelCategory.HAMLET,
        OpenHikesLabelCategory.NEIGHBORHOOD,
        OpenHikesLabelCategory.DWELLING,
        OpenHikesLabelCategory.LOCALITY
    )
    val WATER = keys(OpenHikesLabelCategory.WATER, OpenHikesLabelCategory.GLACIER)
    val PARKS = keys(OpenHikesLabelCategory.PARK)
    val HUTS = keys(OpenHikesLabelCategory.HUT, OpenHikesLabelCategory.SHELTER)
    val TRANSIT = keys(OpenHikesLabelCategory.STATION, OpenHikesLabelCategory.BUS_STOP)
    val MEDICAL = keys(OpenHikesLabelCategory.MEDICAL)
    val LODGING = keys(OpenHikesLabelCategory.LODGING)
    val FOOD = keys(OpenHikesLabelCategory.FOOD)
    val PARKING = keys(OpenHikesLabelCategory.PARKING)
    val POINTS = keys(OpenHikesLabelCategory.POINT)
    val AREAS = keys(OpenHikesLabelCategory.AREA)

    val SUMMITS_AND_VIEWS = keys(
        OpenHikesLabelCategory.PEAK,
        OpenHikesLabelCategory.SADDLE,
        OpenHikesLabelCategory.VIEWPOINT
    )

    /** The points whose names stand under an icon, as Carto writes a summit's, hut's or POI's. */
    val LANDMARKS = SUMMITS_AND_VIEWS + HUTS + TRANSIT + MEDICAL + LODGING + FOOD + PARKING + POINTS

    /** The point names placed under the hiking routes' signs, with the town's other details. */
    val DETAILS = MEDICAL + LODGING + FOOD + keys(OpenHikesLabelCategory.BUS_STOP) + PARKING + POINTS + AREAS

    /**
     * The groups each look is chosen by. MapLibre refuses a `match` that names a category twice,
     * and refuses the whole layer with it, so no category may stand in two groups of one look.
     */
    val SIZE_GROUPS = listOf(MAJOR_PLACES, PLACES, MINOR_PLACES, WATER, PARKS)
    val INK_GROUPS = listOf(
        MINOR_PLACES,
        WATER,
        PARKS,
        HUTS,
        SUMMITS_AND_VIEWS,
        TRANSIT,
        MEDICAL,
        LODGING,
        FOOD,
        PARKING,
        POINTS,
        AREAS
    )
    val FACE_GROUPS = listOf(MAJOR_PLACES, WATER)

    /** Sizes at [SIZE_ZOOM_LOW], [SIZE_ZOOM_MID] and [SIZE_ZOOM_HIGH]. */
    val MAJOR_PLACE_SIZES = Triple(12.sp, 15.sp, 18.sp)
    val PLACE_SIZES = Triple(11.sp, 13.sp, 15.sp)
    val MINOR_PLACE_SIZES = Triple(10.sp, 11.sp, 12.sp)
    val WATER_SIZES = Triple(11.sp, 12.sp, 13.sp)
    val PARK_SIZES = Triple(10.sp, 11.sp, 12.sp)
    val LANDMARK_SIZES = Triple(10.sp, 11.sp, 12.sp)
    val DETAIL_SIZE = 10.sp
    val BUILDING_NAME_SIZE = 10.sp
    val HOUSE_NUMBER_SIZE = 10.sp
}

/**
 * The label spec for the app's current language, read from the configuration: a per-app language
 * change while the map is open gives the map a new spec, and its names are written again.
 */
@Composable
internal fun rememberOpenHikesLabelSpec(distanceUnit: DistanceUnit): OpenHikesLabelSpec {
    val locales = LocalConfiguration.current.locales
    return remember(locales, distanceUnit) {
        val tags = (0 until locales.size()).map { locales[it].toLanguageTag() }
        OpenHikesLabelSpec(
            language = MapNameLanguage.resolve(tags),
            distanceUnit = distanceUnit,
            locale = locales[0]
        )
    }
}

/**
 * The source of the OpenHikes map's names ([OpenHikesLabelTileProvider]): the names of places,
 * water, summits, passes and huts ([OpenHikesNameLabelLayers]) and the names and numbers along
 * roads and paths ([OpenHikesLineLabelLayers]), each written in the app's language and its height
 * in the hiker's units with no lookup at draw time. One source serves both, so each basemap tile is
 * read once for its names.
 */
@Composable
internal fun rememberOpenHikesLabelSource(
    basemapProvider: VectorTileProvider,
    extrasProvider: VectorTileProvider,
    sourceSpec: OpenHikesVectorSourceSpec,
    labelSpec: OpenHikesLabelSpec,
    labelTileProviderFactory: OpenHikesLabelTileProviderFactory,
    retries: LiveMapTileRetries?
): CustomVectorTileSource {
    val provider = remember(basemapProvider, extrasProvider, sourceSpec, labelSpec, labelTileProviderFactory) {
        labelTileProviderFactory.create(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            extrasMinZoom = OPENHIKES_LABEL_EXTRAS_MIN_ZOOM,
            extrasMaxZoom = sourceSpec.extrasMaxZoom,
            spec = labelSpec
        )
    }
    // MapLibre Compose keys the source ID by its zoom options. Changing the provider alone
    // leaves tiles already in view under that ID, with their previous language and units.
    val source = key(labelSpec) {
        rememberCustomVectorTileSource(
            options = CustomVectorTileSourceOptions {
                minZoom = 0
                maxZoom = sourceSpec.basemapMaxZoom
            },
            provider = remember(provider, retries) { provider.askedAgainBy(retries) }
        )
    }
    ExtrasTileRetryEffect(source, provider.extrasRetries, retries, maxZoom = sourceSpec.basemapMaxZoom)
    return source
}

/**
 * The OpenHikes map's names of places, water, summits, passes and huts, from the label [source].
 * One symbol layer writes them all, so MapLibre places them in one order
 * ([OpenHikesLabelTileComposer.PROP_SORT]) and never writes two over each other or over an icon
 * or a route sign placed before them. Street names sit lower, so these names claim space first.
 * The names of everyday places ([OpenHikesLabelStyle.DETAILS]) are left to [OpenHikesDetailLabelLayers].
 */
@Composable
@MaplibreComposable
internal fun OpenHikesNameLabelLayers(source: CustomVectorTileSource, palette: OpenHikesVectorPalette) {
    PointNameLayer(id = "openhikes-name-labels", source = source, palette = palette, details = false)
}

/**
 * What [slot] draws of the everyday points: the icons of its [OpenHikesVectorLayerSlot.icons] turn, and in
 * [OpenHikesVectorLayerSlot.DETAILS] the points' names over them.
 */
@Composable
@MaplibreComposable
internal fun OpenHikesPointSlotLayers(
    slot: OpenHikesVectorLayerSlot,
    source: CustomVectorTileSource,
    palette: OpenHikesVectorPalette
) {
    slot.icons?.let { OpenHikesCatalogIcons(source = source, dark = palette.isDark, turn = it) }
    if (slot == OpenHikesVectorLayerSlot.DETAILS) OpenHikesDetailLabelLayers(source = source, palette = palette)
}

/** Additional Carto points share the name tile's projection, zooms and duplicate suppression. */
@Composable
@MaplibreComposable
private fun OpenHikesCatalogIcons(source: VectorSource, dark: Boolean, turn: OpenHikesIconTurn) {
    val property = if (dark) OpenHikesLabelTileComposer.PROP_DARK_ICON else OpenHikesLabelTileComposer.PROP_ICON
    SymbolLayer(
        id = when (turn) {
            OpenHikesIconTurn.MAIN -> "openhikes-catalog-icons"
            OpenHikesIconTurn.LOW -> "openhikes-small-icons"
            OpenHikesIconTurn.EARLY -> "openhikes-early-icons"
        },
        source = source,
        sourceLayer = OpenHikesLabelTileComposer.ICON_LAYER,
        filter = all(
            feature[OpenHikesLabelTileComposer.PROP_TURN].asString() eq const(turn.key),
            feature[OpenHikesLabelTileComposer.PROP_MIN_ZOOM].asNumber() lte zoom(),
            zoom() lt feature[OpenHikesLabelTileComposer.PROP_MAX_ZOOM].asNumber()
        ),
        sortKey = feature[OpenHikesLabelTileComposer.PROP_SORT].asNumber(),
        iconImage = image(feature[property].asString()),
        // Each sprite already includes two dp of padding on every edge.
        iconPadding = const(DpPadding(left = 0.dp, top = 0.dp, right = 0.dp, bottom = 0.dp)),
        iconOpacity = feature[OpenHikesLabelTileComposer.PROP_OPACITY].asNumber()
    )
}

/**
 * The names of shops, places to eat and sleep, stops and car parks ([OpenHikesLabelStyle.DETAILS])
 * from the label [source], placed under the hiking routes' signs so none of them can take a sign's
 * place ([OpenHikesVectorLayerSlot.DETAILS]).
 */
@Composable
@MaplibreComposable
private fun OpenHikesDetailLabelLayers(source: CustomVectorTileSource, palette: OpenHikesVectorPalette) {
    PointNameLayer(id = "openhikes-detail-name-labels", source = source, palette = palette, details = true)
}

@Composable
@MaplibreComposable
private fun PointNameLayer(
    id: String,
    source: CustomVectorTileSource,
    palette: OpenHikesVectorPalette,
    details: Boolean
) {
    val category = feature[OpenHikesLabelTileComposer.PROP_CATEGORY].asString()
    SymbolLayer(
        id = id,
        source = source,
        sourceLayer = OpenHikesLabelTileComposer.OUTPUT_LAYER,
        minZoom = LABELS_MIN_ZOOM.toFloat(),
        filter = all(
            feature[OpenHikesLabelTileComposer.PROP_MIN_ZOOM].asNumber() lte zoom(),
            zoom() lt feature[OpenHikesLabelTileComposer.PROP_MAX_ZOOM].asNumber(),
            switch(
                input = category,
                case(label = OpenHikesLabelStyle.DETAILS, output = const(details)),
                fallback = const(!details)
            )
        ),
        sortKey = feature[OpenHikesLabelTileComposer.PROP_SORT].asNumber(),
        textField = feature[OpenHikesLabelTileComposer.PROP_LABEL].asString(),
        textFont = labelFont(category),
        textSize = if (details) const(OpenHikesLabelStyle.DETAIL_SIZE) else labelSize(category),
        textColor = labelColor(category, palette),
        textOpacity = feature[OpenHikesLabelTileComposer.PROP_OPACITY].asNumber(const(1f)),
        textHaloColor = const(palette.labelHalo),
        textHaloWidth = const(if (details) 1.dp else LABEL_HALO_WIDTH_DP.dp),
        textHaloBlur = const(LABEL_HALO_BLUR_DP.dp),
        textMaxWidth = const(if (details) 5.em else LABEL_MAX_WIDTH_EM.em),
        textLineHeight = const(LABEL_LINE_HEIGHT_EM.em),
        textPadding = const(if (details) 1.dp else LABEL_PADDING_DP.dp),
        textVariableAnchorOffset = if (details) detailAnchors(category) else null,
        textAnchor = switch(
            input = category,
            case(label = OpenHikesLabelStyle.LANDMARKS, output = const(SymbolAnchor.Top)),
            fallback = const(SymbolAnchor.Center)
        ),
        textOffset = switch(
            input = category,
            case(label = OpenHikesLabelStyle.LANDMARKS, output = textOffset(0.em, LANDMARK_OFFSET_EM.em)),
            fallback = textOffset(0.em, 0.em)
        )
    )
}

/** A street can take the room below a shop. Try above its icon too, keeping area names centered. */
private fun detailAnchors(category: Expression<StringValue>) = switch(
    input = category,
    case(
        label = OpenHikesLabelStyle.AREAS,
        output = textVariableAnchorOffset(SymbolAnchor.Center to textOffset(0.em, 0.em))
    ),
    fallback = textVariableAnchorOffset(
        SymbolAnchor.Top to textOffset(0.em, LANDMARK_OFFSET_EM.em),
        SymbolAnchor.Bottom to textOffset(0.em, (-LANDMARK_OFFSET_EM).em)
    )
)

/**
 * House numbers and building names from the label [source], the lowest of the map's names
 * ([OpenHikesVectorLayerSlot.ADDRESSES]): they fill the open space every other name and sign leaves.
 */
@Composable
@MaplibreComposable
internal fun OpenHikesAddressLabelLayers(source: CustomVectorTileSource, palette: OpenHikesVectorPalette) {
    SymbolLayer(
        id = "openhikes-house-numbers",
        source = source,
        sourceLayer = OpenHikesAddressLabelComposer.OUTPUT_HOUSE_NUMBERS,
        minZoom = OpenHikesAddressLabelComposer.HOUSE_NUMBER_MIN_ZOOM.toFloat(),
        textField = feature[OpenHikesAddressLabelComposer.PROP_LABEL].asString(),
        textFont = const(listOf(OpenHikesGlyphFace.REGULAR.stack)),
        textSize = const(OpenHikesLabelStyle.HOUSE_NUMBER_SIZE),
        textColor = const(palette.labelHouseNumber),
        textHaloColor = const(palette.labelHalo),
        textHaloWidth = const(1.0f.dp),
        textHaloBlur = const(LABEL_HALO_BLUR_DP.dp),
        textPadding = const(LABEL_PADDING_DP.dp)
    )
    SymbolLayer(
        id = "openhikes-building-names",
        source = source,
        sourceLayer = OpenHikesAddressLabelComposer.OUTPUT_BUILDING_NAMES,
        minZoom = OpenHikesAddressLabelComposer.BUILDING_NAME_MIN_ZOOM.toFloat(),
        filter = all(
            feature[OpenHikesAddressLabelComposer.PROP_MIN_ZOOM].asNumber() lte zoom(),
            zoom() lt feature[OpenHikesAddressLabelComposer.PROP_MAX_ZOOM].asNumber()
        ),
        sortKey = feature[OpenHikesAddressLabelComposer.PROP_SORT].asNumber(),
        textField = feature[OpenHikesAddressLabelComposer.PROP_LABEL].asString(),
        textFont = const(listOf(OpenHikesGlyphFace.REGULAR.stack)),
        textSize = const(OpenHikesLabelStyle.BUILDING_NAME_SIZE),
        textColor = const(palette.labelBuilding),
        textHaloColor = const(palette.labelHalo),
        textHaloWidth = const(LABEL_HALO_WIDTH_DP.dp),
        textHaloBlur = const(LABEL_HALO_BLUR_DP.dp),
        textMaxWidth = const(LABEL_MAX_WIDTH_EM.em),
        textLineHeight = const(LABEL_LINE_HEIGHT_EM.em),
        textPadding = const(LABEL_PADDING_DP.dp)
    )
}

/** The extras give huts from their first zoom; below it the basemap's own are named. */
private const val OPENHIKES_LABEL_EXTRAS_MIN_ZOOM = 4

private fun labelFont(category: Expression<StringValue>): Expression<ListValue<StringValue>> = switch(
    input = category,
    case(label = OpenHikesLabelStyle.MAJOR_PLACES, output = const(listOf(OpenHikesGlyphFace.MEDIUM.stack))),
    case(label = OpenHikesLabelStyle.WATER, output = const(listOf(OpenHikesGlyphFace.ITALIC.stack))),
    fallback = const(listOf(OpenHikesGlyphFace.REGULAR.stack))
)

private fun labelSize(category: Expression<StringValue>): Expression<NumberValue<TextUnit>> {
    fun at(pick: (Triple<TextUnit, TextUnit, TextUnit>) -> TextUnit) = switch(
        input = category,
        case(label = OpenHikesLabelStyle.MAJOR_PLACES, output = const(pick(OpenHikesLabelStyle.MAJOR_PLACE_SIZES))),
        case(label = OpenHikesLabelStyle.PLACES, output = const(pick(OpenHikesLabelStyle.PLACE_SIZES))),
        case(label = OpenHikesLabelStyle.MINOR_PLACES, output = const(pick(OpenHikesLabelStyle.MINOR_PLACE_SIZES))),
        case(label = OpenHikesLabelStyle.WATER, output = const(pick(OpenHikesLabelStyle.WATER_SIZES))),
        case(label = OpenHikesLabelStyle.PARKS, output = const(pick(OpenHikesLabelStyle.PARK_SIZES))),
        fallback = const(pick(OpenHikesLabelStyle.LANDMARK_SIZES))
    )
    return interpolate(
        type = linear(),
        input = zoom(),
        SIZE_ZOOM_LOW to at { it.first },
        SIZE_ZOOM_MID to at { it.second },
        SIZE_ZOOM_HIGH to at { it.third }
    )
}

private fun labelColor(category: Expression<StringValue>, palette: OpenHikesVectorPalette): Expression<ColorValue> =
    switch(
        input = category,
        case(label = OpenHikesLabelStyle.MINOR_PLACES, output = const(palette.labelMinorPlace)),
        case(label = OpenHikesLabelStyle.WATER, output = const(palette.labelWater)),
        case(label = OpenHikesLabelStyle.PARKS, output = const(palette.labelPark)),
        case(label = OpenHikesLabelStyle.HUTS, output = const(palette.labelHut)),
        case(label = OpenHikesLabelStyle.SUMMITS_AND_VIEWS, output = const(palette.labelLandmark)),
        case(label = OpenHikesLabelStyle.TRANSIT, output = const(palette.poiTransit)),
        case(label = OpenHikesLabelStyle.MEDICAL, output = const(palette.poiMedical)),
        case(label = OpenHikesLabelStyle.LODGING, output = const(palette.poiLodging)),
        case(label = OpenHikesLabelStyle.FOOD, output = const(palette.poiFood)),
        case(label = OpenHikesLabelStyle.PARKING, output = const(palette.poiParking)),
        case(
            label = OpenHikesLabelStyle.POINTS + OpenHikesLabelStyle.AREAS,
            output = feature[
                if (palette.isDark) OpenHikesLabelTileComposer.PROP_DARK_INK else OpenHikesLabelTileComposer.PROP_INK
            ].convertToColor(const(palette.labelLandmark))
        ),
        fallback = const(palette.labelPlace)
    )
