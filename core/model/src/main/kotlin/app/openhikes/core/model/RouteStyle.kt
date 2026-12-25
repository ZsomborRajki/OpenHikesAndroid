package app.openhikes.core.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

/**
 * Directional chevron geometry and placement metrics in dp for a route line width.
 */
data class RouteChevronMetrics(
    val spacingDp: Double,
    val halfLengthDp: Double,
    val halfWidthDp: Double,
    val strokeWidthDp: Double
)

/**
 * Contrasting monochrome shade for directional chevrons riding atop a tinted line.
 */
object RouteChevronShade {
    const val ALPHA: Float = 0.95f
    private const val DARK_THRESHOLD: Float = 0.6f
    private const val DARK_SHADE: Float = 0.15f
    private const val LIGHT_SHADE: Float = 1.0f

    fun contrastingGray(luminance: Float): Float = if (luminance > DARK_THRESHOLD) DARK_SHADE else LIGHT_SHADE
}

/**
 * Visual line pattern used to draw a hike route on the map and in style swatches.
 */
@Serializable
enum class RouteLinePattern(val id: String) {
    ARROWHEADS("arrowheads"),
    DASHED("dashed"),
    DIRECTIONAL("directional"),
    DOTTED("dotted"),
    SOLID("solid");

    val drawsLine: Boolean
        get() = this != ARROWHEADS

    val drawsChevrons: Boolean
        get() = this == DIRECTIONAL || this == ARROWHEADS

    val chevronsUseRouteTint: Boolean
        get() = this == ARROWHEADS

    val usesRoundCap: Boolean
        get() = this != DASHED

    /**
     * Dash and gap lengths in screen dp for a line of [widthDp]. Empty for unbroken strokes.
     */
    fun dashLengths(widthDp: Double): List<Double> {
        val lineWidth = max(widthDp, MINIMUM_LINE_WIDTH)
        return when (this) {
            SOLID, DIRECTIONAL, ARROWHEADS -> emptyList()
            DASHED -> listOf(
                max(lineWidth * DASH_LENGTH_MULTIPLIER, MINIMUM_DASH_LENGTH),
                max(lineWidth * DASH_GAP_MULTIPLIER, MINIMUM_DASH_GAP)
            )
            DOTTED -> listOf(
                DOT_LENGTH,
                max(lineWidth * DOT_GAP_MULTIPLIER, MINIMUM_DASH_GAP)
            )
        }
    }

    /**
     * Chevron spacing and geometry in dp for [widthDp], or `null` when this pattern
     * does not render directional chevrons.
     */
    fun chevronMetrics(widthDp: Double): RouteChevronMetrics? {
        if (!drawsChevrons) return null
        val lineWidth = max(widthDp, MINIMUM_LINE_WIDTH)
        val scale = if (this == ARROWHEADS) ARROWHEAD_SCALE else 1.0
        val spacing = if (this == ARROWHEADS) ARROWHEAD_SPACING_DP else DIRECTIONAL_SPACING_DP
        return RouteChevronMetrics(
            spacingDp = spacing,
            halfLengthDp = max(MINIMUM_CHEVRON_SIZE_DP, lineWidth * CHEVRON_REACH_MULTIPLIER) * scale,
            halfWidthDp = max(MINIMUM_CHEVRON_SIZE_DP, lineWidth * CHEVRON_SPREAD_MULTIPLIER) * scale,
            strokeWidthDp = max(MINIMUM_CHEVRON_STROKE_DP, lineWidth * CHEVRON_STROKE_MULTIPLIER) * scale
        )
    }

    companion object {
        private const val MINIMUM_LINE_WIDTH = 1.0
        private const val DASH_LENGTH_MULTIPLIER = 3.0
        private const val DASH_GAP_MULTIPLIER = 2.5
        private const val DOT_GAP_MULTIPLIER = 2.0
        private const val MINIMUM_DASH_LENGTH = 6.0
        private const val MINIMUM_DASH_GAP = 4.0
        private const val DOT_LENGTH = 0.1
        private const val DIRECTIONAL_SPACING_DP = 55.0
        private const val ARROWHEAD_SPACING_DP = 38.0
        private const val ARROWHEAD_SCALE = 1.7
        private const val CHEVRON_REACH_MULTIPLIER = 1.1
        private const val CHEVRON_SPREAD_MULTIPLIER = 1.0
        private const val CHEVRON_STROKE_MULTIPLIER = 0.55
        private const val MINIMUM_CHEVRON_SIZE_DP = 3.0
        private const val MINIMUM_CHEVRON_STROKE_DP = 1.5

        val Default: RouteLinePattern = DIRECTIONAL

        val displayOrder: List<RouteLinePattern> = listOf(
            SOLID,
            DIRECTIONAL,
            DASHED,
            DOTTED,
            ARROWHEADS
        )

        fun fromStoredId(id: String?): RouteLinePattern = entries.firstOrNull { it.id == id } ?: Default
    }
}

/**
 * Outline geometry and sentinel hex values for route polylines.
 *
 * A hike whose owner never picked a border stores [NONE_HEX], as the iOS app does, and the map it
 * is drawn on decides that outline: black over a map drawn light and white over one drawn dark,
 * where black is all but the map's own color ([mapDefaultHex]). A border the hiker did pick,
 * [BLACK_HEX] included, stays as it is on every map. [TRANSPARENT_HEX] is a picked border faded to
 * nothing, which is how a border is taken off.
 */
object RouteBorder {
    const val NONE_HEX = ""
    const val BLACK_HEX = "#000000FF"
    const val TRANSPARENT_HEX = "#00000000"
    const val WHITE_HEX = "#FFFFFFFF"
    const val CHARCOAL_HEX = "#2B302CFF"

    private const val WIDTH_DIVISOR = 3.0
    private const val MINIMUM_WIDTH = 1.0
    private const val ALPHA_ZERO_SUFFIX = "00"
    private const val OPAQUE_ALPHA_SUFFIX = "FF"
    private const val RGBA_DIGITS = 8
    private const val RGB_HEX_LENGTH = 7

    val borderSwatches: List<String> = listOf(
        NONE_HEX,
        TRANSPARENT_HEX,
        BLACK_HEX,
        WHITE_HEX,
        CHARCOAL_HEX
    )

    fun width(lineWidthDp: Double): Double = max(lineWidthDp / WIDTH_DIVISOR, MINIMUM_WIDTH)

    /**
     * Whether [borderHex] draws an outline: every border but one faded out, which only an
     * `#RRGGBBAA` hex with a zero alpha is. A six-digit `#RRGGBB`, as a library backup may carry,
     * is opaque whatever its last digits, so `#000000` and `#FFFF00` are a black and a yellow border.
     */
    fun isVisible(borderHex: String): Boolean {
        val digits = borderHex.trim().removePrefix("#")
        val isFadedOut = digits.length == RGBA_DIGITS && digits.endsWith(ALPHA_ZERO_SUFFIX, ignoreCase = true)
        return !isFadedOut
    }

    /**
     * The outline the map draws where nobody picked one: white over a map drawn dark, black over
     * one drawn light. Opaque either way, so the line reads against the map and against the
     * stretches route coloring paints on it.
     */
    fun mapDefaultHex(mapIsDark: Boolean): String = if (mapIsDark) WHITE_HEX else BLACK_HEX

    /**
     * The swatch of [borderHex] as the map draws it, or `null` for a color no swatch draws. A
     * border stored another way (`#FFFFFF`, lower case, or faded out from any color) is the swatch
     * it looks like on the map, so Route Style marks and names it without changing what is saved.
     */
    fun matchingSwatch(borderHex: String): String? {
        val trimmed = borderHex.trim()
        val opaque = if (trimmed.length == RGB_HEX_LENGTH) trimmed + OPAQUE_ALPHA_SUFFIX else trimmed
        return when {
            trimmed.isEmpty() -> NONE_HEX
            !isVisible(trimmed) -> TRANSPARENT_HEX
            else -> borderSwatches.firstOrNull { it.equals(opaque, ignoreCase = true) }
        }
    }

    /** The outline [borderHex] is drawn in on a map drawn dark or light: the hiker's, or the map's. */
    fun resolvedBorderHex(borderHex: String, mapIsDark: Boolean): String =
        borderHex.ifBlank { mapDefaultHex(mapIsDark) }
}

/**
 * Curated outdoor-legible route palette and deterministic FNV-1a hue assignment.
 */
object RouteTint {
    const val DEFAULT_HEX = "#1B7F3B"

    private const val SATURATION = 0.65
    private const val BRIGHTNESS = 0.85
    private const val HUE_STEPS = 3600L
    private const val FNV_OFFSET_BASIS = -3750763034362895579L
    private const val FNV_PRIME = 1099511628211L
    private const val UNSIGNED_BYTE_MASK = 0xffL
    private const val HUE_SECTORS = 6.0
    private const val SECTOR_GREEN = 1
    private const val SECTOR_TEAL = 2
    private const val SECTOR_CYAN = 3
    private const val SECTOR_BLUE = 4
    private const val MAX_COLOR_CHANNEL = 255.0
    private const val SECTOR_MOD = 2.0

    /** Display order is also the order used to assign colors to new hikes. */
    enum class Swatch(val hex: String) {
        GREEN(DEFAULT_HEX),
        ORANGE("#D85A17"),
        BLUE("#1E64B4"),
        RED("#B92B47"),
        AMBER("#C4820E"),
        PURPLE("#7845A8"),
        TEAL("#0E7C7B"),
        INDIGO("#3A5199")
    }

    val palette: List<String> = Swatch.entries.map { it.hex }

    fun forIndex(index: Int): String = palette[Math.floorMod(index, palette.size)]

    fun stableForKey(key: String): String {
        val hash = fnv1a64(key.encodeToByteArray())
        val step = Math.floorMod(hash, HUE_STEPS)
        val hue = step.toDouble() / HUE_STEPS.toDouble()
        return hsvToHex(hue = hue, saturation = SATURATION, value = BRIGHTNESS)
    }

    private fun fnv1a64(bytes: ByteArray): Long {
        var hash = FNV_OFFSET_BASIS
        for (byte in bytes) {
            hash = hash xor (byte.toLong() and UNSIGNED_BYTE_MASK)
            hash *= FNV_PRIME
        }
        return hash
    }

    private fun hsvToHex(hue: Double, saturation: Double, value: Double): String {
        val scaledHue = (hue * HUE_SECTORS)
        val sector = floor(scaledHue).toInt() % HUE_SECTORS.toInt()
        val chroma = value * saturation
        val second = chroma * (1.0 - abs((scaledHue % SECTOR_MOD) - 1.0))
        val match = value - chroma
        val (rPrime, gPrime, bPrime) = when (sector) {
            0 -> Triple(chroma, second, 0.0)
            SECTOR_GREEN -> Triple(second, chroma, 0.0)
            SECTOR_TEAL -> Triple(0.0, chroma, second)
            SECTOR_CYAN -> Triple(0.0, second, chroma)
            SECTOR_BLUE -> Triple(second, 0.0, chroma)
            else -> Triple(chroma, 0.0, second)
        }
        val red = ((rPrime + match) * MAX_COLOR_CHANNEL).roundToInt().coerceIn(0, MAX_COLOR_CHANNEL.toInt())
        val green = ((gPrime + match) * MAX_COLOR_CHANNEL).roundToInt().coerceIn(0, MAX_COLOR_CHANNEL.toInt())
        val blue = ((bPrime + match) * MAX_COLOR_CHANNEL).roundToInt().coerceIn(0, MAX_COLOR_CHANNEL.toInt())
        return "#%02X%02X%02X".format(Locale.ROOT, red, green, blue)
    }
}

/**
 * Validated user update for how a hike's polyline renders on the map.
 */
data class RouteStyleUpdate(
    val tintHex: String,
    val routeBorderHex: String,
    val routeWidthDp: Double,
    val linePattern: RouteLinePattern
) {
    val clampedWidthDp: Double
        get() = routeWidthDp.coerceIn(MIN_ROUTE_WIDTH_DP, MAX_ROUTE_WIDTH_DP)

    companion object {
        const val MIN_ROUTE_WIDTH_DP = 1.0
        const val MAX_ROUTE_WIDTH_DP = 12.0
    }
}
