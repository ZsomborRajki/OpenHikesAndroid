package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkShareGroundTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()
    private val middleGray = 0xFF777777.toInt()

    @Test
    fun brightnessIsTheGrayOfTheSameLuminance() {
        val ground = WalkShareGround.fromPixels(intArrayOf(white, black, middleGray, 0xFF00FF00.toInt()), 2, 2)!!

        assertThat(ground.brightest(WalkShareRect(0.0, 0.0, 0.5, 0.5))).isWithin(1e-3).of(1.0)
        assertThat(ground.brightest(WalkShareRect(0.5, 0.0, 0.5, 0.5))).isWithin(1e-3).of(0.0)
        // A gray is as bright as itself.
        assertThat(ground.brightest(WalkShareRect(0.0, 0.5, 0.5, 0.5))).isWithin(2e-3).of(0x77 / 255.0)
        // Pure green carries most of the light: brighter than its share of the channels.
        assertThat(ground.brightest(WalkShareRect(0.5, 0.5, 0.5, 0.5))).isGreaterThan(0.8)
    }

    @Test
    fun aRectReadsTheBrightestCellItReaches() {
        val ground = WalkShareGround.fromPixels(IntArray(16) { if (it == 15) white else black }, 4, 4)!!

        assertThat(ground.brightest(WalkShareRect(0.0, 0.0, 0.7, 0.7))).isEqualTo(0.0)
        // Only just over the corner cell still reads it.
        assertThat(ground.brightest(WalkShareRect(0.0, 0.0, 0.76, 0.76))).isWithin(1e-3).of(1.0)
    }

    @Test
    fun aRectOffThePictureOrNotFiniteReadsNothing() {
        val ground = WalkShareGround.fromPixels(IntArray(4) { white }, 2, 2)!!

        assertThat(ground.brightest(WalkShareRect(1.2, 0.0, 0.5, 0.5))).isEqualTo(0.0)
        assertThat(ground.brightest(WalkShareRect(Double.NaN, 0.0, 0.5, 0.5))).isEqualTo(0.0)
        // Partly off it reads the part on it.
        assertThat(ground.brightest(WalkShareRect(-0.5, -0.5, 0.7, 0.7))).isWithin(1e-3).of(1.0)
    }

    @Test
    fun aPictureWithNoPixelsHasNoGround() {
        assertThat(WalkShareGround.fromPixels(IntArray(0), 0, 0)).isNull()
        assertThat(WalkShareGround.fromPixels(IntArray(3), 2, 2)).isNull()
    }
}
