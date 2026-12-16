package app.openhikes.core.map

import kotlin.math.max

/**
 * Spec for a glow halo underneath narrow waterway lines (`stream`, `canal`, `ditch`, `drain`).
 */
internal data class WaterwayGlowSpec(
    val alpha: Float,
    val widthDp: Float,
    val dashDp: Float,
    val gapDp: Float,
    val includeCulverts: Boolean
) {
    val dashArrayInWidths: List<Float>
        get() = listOf(dashDp / widthDp, gapDp / widthDp)
}

/**
 * Spec for a 3-pass culvert / underground tunnel segment at a given zoom level.
 */
internal data class WaterwayCulvertSpec(
    val outerWidthDp: Float,
    val innerWidthDp: Float,
    val dashDp: Float = CULVERT_DASH_DP,
    val gapDp: Float = CULVERT_GAP_DP
) {
    val dashArrayInOuterWidths: List<Float>
        get() = listOf(dashDp / outerWidthDp, gapDp / outerWidthDp)

    companion object {
        private const val CULVERT_DASH_DP = 4f
        private const val CULVERT_GAP_DP = 2f
    }
}

/**
 * Solid waterway stroke width over a single zoom band `[zoom, zoom + 1)` (or `MAX_ZOOM+`).
 */
internal data class WaterwaySolidSpec(val startWidthDp: Float, val endWidthDp: Float, val includeCulverts: Boolean)

/**
 * Discrete zoom band `[zoom, zoom + 1)` (or open-ended at `MAX_ZOOM`) for glow, intermittent, or culvert strokes.
 */
internal data class WaterwayZoomBand<T>(
    val id: String,
    val kinds: List<String>,
    val zoom: Int,
    val isTopOpenEnded: Boolean,
    val spec: T
) {
    val minZoom: Float get() = zoom.toFloat()
    val maxZoom: Float? get() = if (isTopOpenEnded) null else (zoom + 1).toFloat()
}

internal data class WaterwayDashSpec(val widthDp: Float, val dashDp: Float, val gapDp: Float) {
    val dashArrayInWidths: List<Float>
        get() = listOf(dashDp / widthDp, gapDp / widthDp)
}

/**
 * Complete zoom-dependent Carto styling plan for OpenHikes waterways (`water_lines`), matching
 * iOS `VectorTilePainter+Ground.swift` widths, glows, intermittent dashes, and 3-pass culverts.
 */
internal object OpenHikesWaterRenderPlan {
    const val RIVER_MIN_ZOOM = 8
    const val STREAM_MIN_ZOOM = 12
    const val MAX_ZOOM = 18

    private const val RIVER_TUNNEL_MIN_ZOOM = 12
    private const val MINOR_TUNNEL_MIN_ZOOM = 14
    private const val CANAL_GLOW_MAX_ZOOM = 14
    private const val STREAM_GLOW_MIN_ZOOM = 13
    private const val STREAM_GLOW_MAX_ZOOM = 17
    private const val GLOW_PADDING_DP = 0.6f
    private const val CANAL_SCALE = 1.4f
    private const val SHALLOW_INTERMITTENT_MAX_ZOOM = 11
    private const val SHALLOW_DASH_DP = 8f
    private const val SHALLOW_GAP_DP = 4f
    private const val DEEP_DASH_DP = 4f
    private const val DEEP_GAP_DP = 3f
    private const val MINOR_CULVERT_Z15_ZOOM = 15
    private const val MINOR_CULVERT_Z15_EXTRA_DP = 1.5f
    private const val MINOR_CULVERT_EXTRA_DP = 1.0f

    private val MINOR_GLOW_KINDS: Set<String> = setOf("stream", "ditch", "drain")

    private val RIVER_WIDTHS: Map<Int, Float> = mapOf(
        8 to 0.7f,
        9 to 1.2f,
        10 to 1.5f,
        11 to 1.5f,
        12 to 2.3f,
        13 to 3.0f,
        14 to 4.5f,
        15 to 6.0f,
        16 to 8.0f,
        17 to 10.0f,
        18 to 12.0f
    )

    private val STREAM_WIDTHS: Map<Int, Float> = mapOf(
        12 to 0.8f,
        13 to 1.4f,
        14 to 2.0f,
        15 to 2.5f,
        16 to 3.0f,
        17 to 3.5f,
        18 to 4.0f
    )

    private val DITCH_DRAIN_WIDTHS: Map<Int, Float> = mapOf(
        12 to 0.8f,
        13 to 1.4f,
        14 to 2.0f,
        15 to 2.0f,
        16 to 2.0f,
        17 to 3.0f,
        18 to 3.0f
    )

    private val GLOW_ALPHAS: Map<Int, Float> = mapOf(
        13 to 0.70f,
        14 to 0.85f,
        15 to 0.85f,
        16 to 0.75f,
        17 to 0.60f
    )

    private val RIVER_TUNNEL_INSETS: Map<Int, Float> = mapOf(
        12 to 1.5f,
        13 to 2.0f,
        14 to 3.0f,
        15 to 3.0f,
        16 to 3.0f,
        17 to 3.0f,
        18 to 4.0f
    )

    private val MINOR_TUNNEL_INSETS: Map<Int, Float> = mapOf(
        14 to 0.5f,
        15 to 1.0f,
        16 to 1.5f,
        17 to 1.5f,
        18 to 1.5f
    )

    internal val KIND_GROUPS: List<Pair<String, List<String>>> = listOf(
        "river" to listOf("river"),
        "stream" to listOf("stream"),
        "canal" to listOf("canal"),
        "ditch-drain" to listOf("ditch", "drain")
    )

    internal val glowZoomRange: IntRange = STREAM_GLOW_MIN_ZOOM..STREAM_GLOW_MAX_ZOOM

    val solidBands: List<WaterwayZoomBand<WaterwaySolidSpec>> by lazy {
        WaterBandBuilder.buildSolidBands()
    }
    val solidGlowBands: List<WaterwayZoomBand<WaterwayGlowSpec>> by lazy {
        WaterBandBuilder.buildGlowBands(intermittent = false)
    }
    val intermittentGlowBands: List<WaterwayZoomBand<WaterwayGlowSpec>> by lazy {
        WaterBandBuilder.buildGlowBands(intermittent = true)
    }
    val intermittentBands: List<WaterwayZoomBand<WaterwayDashSpec>> by lazy {
        WaterBandBuilder.buildIntermittentBands()
    }
    val culvertBands: List<WaterwayZoomBand<WaterwayCulvertSpec>> by lazy {
        WaterBandBuilder.buildCulvertBands()
    }

    fun minZoomFor(kind: String): Int? = when (kind) {
        "river" -> RIVER_MIN_ZOOM
        "stream", "canal", "ditch", "drain" -> STREAM_MIN_ZOOM
        else -> null
    }

    fun tunnelMinZoomFor(kind: String): Int = if (kind == "river") RIVER_TUNNEL_MIN_ZOOM else MINOR_TUNNEL_MIN_ZOOM

    fun widthDp(kind: String, zoom: Int): Float? {
        val clamped = zoom.coerceAtMost(MAX_ZOOM)
        return when (kind) {
            "river" -> RIVER_WIDTHS[clamped]
            "stream" -> STREAM_WIDTHS[clamped]
            "canal" -> STREAM_WIDTHS[clamped]?.times(CANAL_SCALE)
            "ditch", "drain" -> DITCH_DRAIN_WIDTHS[clamped]
            else -> null
        }
    }

    fun glowSpec(kind: String, zoom: Int): WaterwayGlowSpec? {
        val width = widthDp(kind, zoom) ?: return null
        val isCanalGlow = kind == "canal" && zoom in STREAM_GLOW_MIN_ZOOM..CANAL_GLOW_MAX_ZOOM
        val isMinorGlow = kind in MINOR_GLOW_KINDS && zoom in STREAM_GLOW_MIN_ZOOM..STREAM_GLOW_MAX_ZOOM
        val alpha = if (isCanalGlow || isMinorGlow) GLOW_ALPHAS[zoom] else null
        val (dash, gap) = dashLengthsDp(zoom)
        return alpha?.let {
            WaterwayGlowSpec(
                alpha = it,
                widthDp = width + GLOW_PADDING_DP,
                dashDp = dash,
                gapDp = gap,
                includeCulverts = zoom < tunnelMinZoomFor(kind)
            )
        }
    }

    fun intermittentDash(kind: String, zoom: Int): WaterwayDashSpec? {
        val width = widthDp(kind, zoom) ?: return null
        val (dash, gap) = dashLengthsDp(zoom)
        return WaterwayDashSpec(widthDp = width, dashDp = dash, gapDp = gap)
    }

    fun culvertSpec(kind: String, zoom: Int): WaterwayCulvertSpec? {
        val clamped = zoom.coerceAtMost(MAX_ZOOM)
        val width = widthDp(kind, clamped) ?: return null
        val inset = if (kind == "river") RIVER_TUNNEL_INSETS[clamped] else MINOR_TUNNEL_INSETS[clamped]
        return inset?.let {
            val extra = when {
                kind == "river" -> 0f
                clamped == MINOR_CULVERT_Z15_ZOOM -> MINOR_CULVERT_Z15_EXTRA_DP
                else -> MINOR_CULVERT_EXTRA_DP
            }
            WaterwayCulvertSpec(
                outerWidthDp = width + extra,
                innerWidthDp = max(width - it, 0f)
            )
        }
    }

    private fun dashLengthsDp(zoom: Int): Pair<Float, Float> = if (zoom <= SHALLOW_INTERMITTENT_MAX_ZOOM) {
        SHALLOW_DASH_DP to SHALLOW_GAP_DP
    } else {
        DEEP_DASH_DP to DEEP_GAP_DP
    }
}

private object WaterBandBuilder {
    fun buildSolidBands(): List<WaterwayZoomBand<WaterwaySolidSpec>> =
        OpenHikesWaterRenderPlan.KIND_GROUPS.flatMap { (slug, kinds) ->
            val primary = kinds.first()
            val minZoom = OpenHikesWaterRenderPlan.minZoomFor(primary) ?: OpenHikesWaterRenderPlan.STREAM_MIN_ZOOM
            val tunnelMin = OpenHikesWaterRenderPlan.tunnelMinZoomFor(primary)
            (minZoom..OpenHikesWaterRenderPlan.MAX_ZOOM).mapNotNull { z ->
                OpenHikesWaterRenderPlan.widthDp(primary, z)?.let { startWidth ->
                    val endWidth = OpenHikesWaterRenderPlan.widthDp(primary, z + 1) ?: startWidth
                    WaterwayZoomBand(
                        id = "openhikes-waterway-$slug-z$z",
                        kinds = kinds,
                        zoom = z,
                        isTopOpenEnded = z == OpenHikesWaterRenderPlan.MAX_ZOOM,
                        spec = WaterwaySolidSpec(
                            startWidthDp = startWidth,
                            endWidthDp = endWidth,
                            includeCulverts = z < tunnelMin
                        )
                    )
                }
            }
        }

    fun buildGlowBands(intermittent: Boolean): List<WaterwayZoomBand<WaterwayGlowSpec>> {
        val suffix = if (intermittent) "intermittent-glow" else "glow"
        return OpenHikesWaterRenderPlan.KIND_GROUPS.flatMap { (slug, kinds) ->
            val primary = kinds.first()
            OpenHikesWaterRenderPlan.glowZoomRange.mapNotNull { z ->
                OpenHikesWaterRenderPlan.glowSpec(primary, z)?.let { glow ->
                    WaterwayZoomBand(
                        id = "openhikes-waterway-$slug-$suffix-z$z",
                        kinds = kinds,
                        zoom = z,
                        isTopOpenEnded = false,
                        spec = glow
                    )
                }
            }
        }
    }

    fun buildIntermittentBands(): List<WaterwayZoomBand<WaterwayDashSpec>> =
        OpenHikesWaterRenderPlan.KIND_GROUPS.flatMap { (slug, kinds) ->
            val primary = kinds.first()
            val minZoom = OpenHikesWaterRenderPlan.minZoomFor(primary) ?: OpenHikesWaterRenderPlan.STREAM_MIN_ZOOM
            (minZoom..OpenHikesWaterRenderPlan.MAX_ZOOM).mapNotNull { z ->
                OpenHikesWaterRenderPlan.intermittentDash(primary, z)?.let { spec ->
                    WaterwayZoomBand(
                        id = "openhikes-waterway-$slug-intermittent-z$z",
                        kinds = kinds,
                        zoom = z,
                        isTopOpenEnded = z == OpenHikesWaterRenderPlan.MAX_ZOOM,
                        spec = spec
                    )
                }
            }
        }

    fun buildCulvertBands(): List<WaterwayZoomBand<WaterwayCulvertSpec>> =
        OpenHikesWaterRenderPlan.KIND_GROUPS.flatMap { (slug, kinds) ->
            val primary = kinds.first()
            val tunnelMin = OpenHikesWaterRenderPlan.tunnelMinZoomFor(primary)
            (tunnelMin..OpenHikesWaterRenderPlan.MAX_ZOOM).mapNotNull { z ->
                OpenHikesWaterRenderPlan.culvertSpec(primary, z)?.let { spec ->
                    WaterwayZoomBand(
                        id = "openhikes-waterway-$slug-culvert-z$z",
                        kinds = kinds,
                        zoom = z,
                        isTopOpenEnded = z == OpenHikesWaterRenderPlan.MAX_ZOOM,
                        spec = spec
                    )
                }
            }
        }
}
