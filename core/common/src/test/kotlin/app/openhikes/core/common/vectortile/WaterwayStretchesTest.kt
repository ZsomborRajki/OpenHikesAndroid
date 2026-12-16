package app.openhikes.core.common.vectortile

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WaterwayStretchesTest {
    @Test
    fun splitsOnlySeasonalStretchOfContinuousStreamLeavingPerennialStretchIntact() {
        val continuousStream = listOf(listOf(MvtPoint(512, 2048), MvtPoint(3584, 2048)))
        val upperSeasonal = listOf(listOf(MvtPoint(512, 2048), MvtPoint(2048, 2048)))
        val matcher = WaterwayStretches(
            lines = listOf(WaterwayStretchLine(parts = upperSeasonal, reach = 32.0)),
            extent = 4096,
            pieceLength = 112.0
        )

        val split = checkNotNull(matcher.split(continuousStream))
        assertThat(split.along).hasSize(1)
        assertThat(split.rest).hasSize(1)
        assertThat(split.along.single().first()).isEqualTo(MvtPoint(512, 2048))
        assertThat(split.along.single().last().x).isIn(1950..2150)
        assertThat(split.rest.single().first().x).isEqualTo(split.along.single().last().x)
        assertThat(split.rest.single().last()).isEqualTo(MvtPoint(3584, 2048))
    }

    @Test
    fun crossingPerennialRiverIsNotMatchedAsSeasonalOrCulvert() {
        val river = listOf(listOf(MvtPoint(2048, 512), MvtPoint(2048, 3584)))
        val seasonalStream = listOf(listOf(MvtPoint(512, 2048), MvtPoint(3584, 2048)))
        val matcher = WaterwayStretches(
            lines = listOf(WaterwayStretchLine(parts = seasonalStream, reach = 40.0)),
            extent = 4096,
            pieceLength = 64.0
        )

        assertThat(matcher.split(river)).isNull()
    }

    @Test
    fun splitsCulvertReachInShortPiecesAndKeepsOpenWaterOutside() {
        val stream = listOf(listOf(MvtPoint(512, 2048), MvtPoint(3584, 2048)))
        val culvert = listOf(listOf(MvtPoint(1900, 2048), MvtPoint(2100, 2048)))
        val matcher = WaterwayStretches(
            lines = listOf(WaterwayStretchLine(parts = culvert, reach = 40.0)),
            extent = 4096,
            pieceLength = 16.0
        )

        val split = checkNotNull(matcher.split(stream))
        assertThat(split.along).hasSize(1)
        assertThat(split.rest).hasSize(2)
        assertThat(split.along.single().first().x).isIn(1850..1950)
        assertThat(split.along.single().last().x).isIn(2050..2150)
    }

    @Test
    fun stopsMatchingOnceItsStepsRunOut() {
        val stream = listOf(listOf(MvtPoint(512, 2048), MvtPoint(3584, 2048)))
        val matcher = WaterwayStretches(
            lines = listOf(WaterwayStretchLine(parts = stream, reach = 32.0)),
            extent = 4096,
            pieceLength = 16.0,
            budget = VectorTileWorkBudget(steps = 100L)
        )

        val error = runCatching { matcher.split(stream) }.exceptionOrNull()

        assertThat(error).isInstanceOf(VectorTileWorkBudgetExceeded::class.java)
    }
}
