package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.expm1
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-JVM north-west hillshading engine computing premultiplied RGBA relief pixels and WCAG
 * luminance-ceiling clamping from a tile's [ReliefHeights].
 *
 * Ports iOS `ReliefShading.swift`: level ground takes zero tint, fine + broad (45%) slopes blend
 * mountain-scale form with ridge detail, shadow knee (`1.5`) keeps dark slopes legible, and dark
 * terrain enforces a luminance ceiling (`0.055`) under water and streets.
 */
object ReliefShading {
    private const val HALF_TURN_DEGREES = 180.0
    private const val BYTES_PER_PIXEL = 4
    private const val MAX_CHANNEL = 255.0
    private const val MAX_BYTE_INT = 255
    private const val LINEAR_THRESHOLD = 0.04045
    private const val LINEAR_DIVISOR = 12.92
    private const val GAMMA_OFFSET = 0.055
    private const val GAMMA_DIVISOR = 1.055
    private const val GAMMA_EXPONENT = 2.4
    private const val LUMA_RED = 0.2126
    private const val LUMA_GREEN = 0.7152
    private const val LUMA_BLUE = 0.0722
    private const val HALF_ROOM = 2.0
    private const val DOUBLE_SAMPLE_SPAN = 2f
    private const val BYTE_MASK = 0xFF
    private const val RED_OFFSET = 0
    private const val GREEN_OFFSET = 1
    private const val BLUE_OFFSET = 2
    private const val ALPHA_OFFSET = 3

    private val LINEAR_CHANNELS = DoubleArray(MAX_BYTE_INT + 1) { value ->
        val encoded = value.toDouble() / MAX_CHANNEL
        if (encoded <= LINEAR_THRESHOLD) {
            encoded / LINEAR_DIVISOR
        } else {
            ((encoded + GAMMA_OFFSET) / GAMMA_DIVISOR).pow(GAMMA_EXPONENT)
        }
    }

    data class Tint(val red: Double, val green: Double, val blue: Double, val strength: Double)

    data class Look(
        val azimuth: Double = DEFAULT_AZIMUTH,
        val altitude: Double = DEFAULT_ALTITUDE,
        val shadow: Tint = LIGHT_SHADOW,
        val light: Tint = LIGHT_HIGHLIGHT,
        val knee: Double = DEFAULT_KNEE,
        val steepness: Double = DEFAULT_STEEPNESS,
        val broadShare: Double = DEFAULT_BROAD_SHARE,
        val exaggeration: List<Double> = DEFAULT_EXAGGERATION,
        val ceiling: Double? = null
    ) {
        fun exaggerationAtZoom(zoom: Int): Double {
            if (exaggeration.isEmpty()) return 1.0
            val index = (zoom - ReliefHeights.MINIMUM_ZOOM).coerceIn(0, exaggeration.lastIndex)
            return exaggeration[index]
        }

        companion object {
            private const val DEFAULT_AZIMUTH = 315.0
            private const val DEFAULT_ALTITUDE = 45.0
            private const val DEFAULT_KNEE = 1.5
            private const val DEFAULT_STEEPNESS = 0.06
            private const val DEFAULT_BROAD_SHARE = 0.45
            private val DEFAULT_EXAGGERATION = listOf(1.8, 1.6, 1.45, 1.3, 1.2)

            private val LIGHT_SHADOW = Tint(red = 0.16, green = 0.18, blue = 0.21, strength = 0.36)
            private val LIGHT_HIGHLIGHT = Tint(red = 1.00, green = 0.99, blue = 0.93, strength = 0.55)

            private val DARK_SHADOW = Tint(red = 0.02, green = 0.03, blue = 0.04, strength = 0.36)
            private val DARK_HIGHLIGHT = Tint(red = 1.00, green = 0.96, blue = 0.84, strength = 0.18)
            private const val DARK_CEILING = 0.055

            /** Light terrain hillshade look. */
            val LIGHT = Look()

            /** Dark terrain hillshade look with 0.055 luminance ceiling (1.2:1 under dark water). */
            val DARK = Look(
                shadow = DARK_SHADOW,
                light = DARK_HIGHLIGHT,
                ceiling = DARK_CEILING
            )

            /**
             * Dark hillshade look tuned for standalone GPU alpha compositing over dark vector fills
             * without pixel readback: caps highlight alpha so lit woods stay below water luminance
             * while preserving warm north-west slope relief and full shadow depth.
             */
            val DARK_OVERLAY = DARK.copy(
                light = DARK_HIGHLIGHT.copy(strength = 0.12),
                steepness = 0.03
            )
        }
    }

    /**
     * Per-sample shade (`-1f..1f`, `Float.NaN` on outer edge / missing data) and steepness (`0f..1f`).
     */
    class LightGrid(val width: Int, val shade: FloatArray, val steep: FloatArray)

    private class Sun(look: Look) {
        val east: Float
        val south: Float
        val up: Float

        init {
            val az = look.azimuth * PI / HALF_TURN_DEGREES
            val alt = look.altitude * PI / HALF_TURN_DEGREES
            east = (sin(az) * cos(alt)).toFloat()
            south = (-cos(az) * cos(alt)).toFloat()
            up = sin(alt).toFloat()
        }

        fun shade(slopeEast: Float, slopeSouth: Float): Float {
            val length = sqrt(1f + slopeEast * slopeEast + slopeSouth * slopeSouth)
            val lit = maxOf((up - slopeEast * east - slopeSouth * south) / length, 0f)
            return if (lit < up) (lit - up) / up else (lit - up) / (1f - up)
        }
    }

    /**
     * Computes per-sample [LightGrid] for [heights] under [look].
     */
    fun light(heights: ReliefHeights, look: Look = Look.LIGHT): LightGrid {
        val width = heights.width
        val count = width * width
        val shadeOut = FloatArray(count) { Float.NaN }
        val steepOut = FloatArray(count)
        val exaggeration = look.exaggerationAtZoom(heights.tile.z).toFloat()
        val sun = Sun(look)
        val fine = heights.heights
        val broadShare = look.broadShare.toFloat()
        val broad = if (broadShare > 0f) heights.broad else null
        for (row in 1 until width - 1) {
            val run = exaggeration / (DOUBLE_SAMPLE_SPAN * heights.metersPerSample[row])
            val rowOffset = row * width
            for (column in 1 until width - 1) {
                val index = rowOffset + column
                val slopeEast = (fine[index + 1] - fine[index - 1]) * run
                val slopeSouth = (fine[index + width] - fine[index - width]) * run
                if (!fine[index].isNaN() && !slopeEast.isNaN() && !slopeSouth.isNaN()) {
                    val baseShade = sun.shade(slopeEast, slopeSouth)
                    val blended = blendBroadShade(
                        baseShade = baseShade,
                        broad = broad,
                        index = index,
                        width = width,
                        run = run,
                        broadShare = broadShare,
                        sun = sun
                    )
                    val rise = slopeEast * slopeEast + slopeSouth * slopeSouth
                    shadeOut[index] = blended
                    steepOut[index] = 1f - 1f / sqrt(1f + rise)
                }
            }
        }
        return LightGrid(width = width, shade = shadeOut, steep = steepOut)
    }

    @Suppress("LongParameterList")
    private fun blendBroadShade(
        baseShade: Float,
        broad: FloatArray?,
        index: Int,
        width: Int,
        run: Float,
        broadShare: Float,
        sun: Sun
    ): Float {
        if (broad == null) return baseShade
        val wideEast = (broad[index + 1] - broad[index - 1]) * run
        val wideSouth = (broad[index + width] - broad[index - width]) * run
        return if (!wideEast.isNaN() && !wideSouth.isNaN()) {
            baseShade + (sun.shade(wideEast, wideSouth) - baseShade) * broadShare
        } else {
            baseShade
        }
    }

    /**
     * Renders [heights] as a tightly packed premultiplied RGBA8888 byte buffer (`width * width * 4`),
     * one pixel per sample with margins included for seamless bilinear scaling.
     */
    fun renderPremultipliedRgba(heights: ReliefHeights, look: Look = Look.LIGHT): ByteArray {
        val grid = light(heights, look)
        val pixels = ByteArray(grid.width * grid.width * BYTES_PER_PIXEL)
        val kneeNorm = if (look.knee > 0.0) 1.0 - exp(-look.knee) else 1.0
        for (index in grid.shade.indices) {
            val shade = grid.shade[index]
            if (shade.isNaN()) continue
            val steep = grid.steep[index].toDouble()
            if (shade < 0f) {
                val rawDepth = (-shade).toDouble()
                val depth = if (look.knee > 0.0) (1.0 - exp(-look.knee * rawDepth)) / kneeNorm else rawDepth
                writePremultiplied(
                    tint = look.shadow,
                    opacity = depth * look.shadow.strength + steep * look.steepness,
                    pixels = pixels,
                    pixelIndex = index
                )
            } else {
                val opacity = shade.toDouble() * look.light.strength - steep * look.steepness
                if (opacity < 0.0) {
                    writePremultiplied(look.shadow, -opacity, pixels, index)
                } else {
                    writePremultiplied(look.light, opacity, pixels, index)
                }
            }
        }
        return pixels
    }

    /**
     * Holds lightened sRGB RGBA8888 pixels in [lit] below [ceiling] relative luminance against the
     * unlit [ground] buffer before relief was applied, leaving darkened pixels untouched.
     */
    fun holdLight(lit: ByteArray, ground: ByteArray, width: Int, height: Int, bytesPerRow: Int, ceiling: Double) {
        if (width <= 0 || height <= 0 || bytesPerRow < width * BYTES_PER_PIXEL) return
        val requiredBytes = bytesPerRow * height
        if (lit.size < requiredBytes || ground.size < requiredBytes) return
        for (row in 0 until height) {
            val rowStart = row * bytesPerRow
            for (column in 0 until width) {
                holdPixel(lit, ground, rowStart + column * BYTES_PER_PIXEL, ceiling)
            }
        }
    }

    /**
     * Easing function keeping all of [lift] up to half of [room] and asymptotically approaching
     * [room] above that so highlights never cross the ceiling.
     */
    fun eased(lift: Double, room: Double): Double = when {
        room <= 0.0 -> 0.0
        lift <= room / HALF_ROOM -> lift
        else -> {
            val whole = room / HALF_ROOM
            whole - whole * expm1(-(lift - whole) / whole)
        }
    }

    /**
     * WCAG relative luminance of the sRGB pixel at byte [offset] (red, green, blue first).
     */
    fun luminance(pixels: ByteArray, offset: Int): Double {
        val r = pixels[offset + RED_OFFSET].toInt() and BYTE_MASK
        val g = pixels[offset + GREEN_OFFSET].toInt() and BYTE_MASK
        val b = pixels[offset + BLUE_OFFSET].toInt() and BYTE_MASK
        return LUMA_RED * LINEAR_CHANNELS[r] +
            LUMA_GREEN * LINEAR_CHANNELS[g] +
            LUMA_BLUE * LINEAR_CHANNELS[b]
    }

    private fun holdPixel(lit: ByteArray, ground: ByteArray, offset: Int, ceiling: Double) {
        val before = luminance(ground, offset)
        val after = luminance(lit, offset)
        if (after <= before) return
        val lift = after - before
        val share = eased(lift, ceiling - before) / lift
        val fromR = (ground[offset + RED_OFFSET].toInt() and BYTE_MASK).toDouble()
        val fromG = (ground[offset + GREEN_OFFSET].toInt() and BYTE_MASK).toDouble()
        val fromB = (ground[offset + BLUE_OFFSET].toInt() and BYTE_MASK).toDouble()
        val toR = (lit[offset + RED_OFFSET].toInt() and BYTE_MASK).toDouble()
        val toG = (lit[offset + GREEN_OFFSET].toInt() and BYTE_MASK).toDouble()
        val toB = (lit[offset + BLUE_OFFSET].toInt() and BYTE_MASK).toDouble()
        val mixR = fromR + (toR - fromR) * share
        val mixG = fromG + (toG - fromG) * share
        val mixB = fromB + (toB - fromB) * share
        lit[offset + RED_OFFSET] = mixR.roundToInt().coerceIn(0, MAX_BYTE_INT).toByte()
        lit[offset + GREEN_OFFSET] = mixG.roundToInt().coerceIn(0, MAX_BYTE_INT).toByte()
        lit[offset + BLUE_OFFSET] = mixB.roundToInt().coerceIn(0, MAX_BYTE_INT).toByte()
        if (luminance(lit, offset) >= ceiling) {
            lit[offset + RED_OFFSET] = floor(mixR).toInt().coerceIn(0, MAX_BYTE_INT).toByte()
            lit[offset + GREEN_OFFSET] = floor(mixG).toInt().coerceIn(0, MAX_BYTE_INT).toByte()
            lit[offset + BLUE_OFFSET] = floor(mixB).toInt().coerceIn(0, MAX_BYTE_INT).toByte()
        }
    }

    private fun writePremultiplied(tint: Tint, opacity: Double, pixels: ByteArray, pixelIndex: Int) {
        val alpha = opacity.coerceIn(0.0, 1.0)
        val offset = pixelIndex * BYTES_PER_PIXEL
        pixels[offset + RED_OFFSET] = (tint.red * alpha * MAX_CHANNEL).roundToInt().toByte()
        pixels[offset + GREEN_OFFSET] = (tint.green * alpha * MAX_CHANNEL).roundToInt().toByte()
        pixels[offset + BLUE_OFFSET] = (tint.blue * alpha * MAX_CHANNEL).roundToInt().toByte()
        pixels[offset + ALPHA_OFFSET] = (alpha * MAX_CHANNEL).roundToInt().toByte()
    }
}
