package app.openhikes.core.map

import app.openhikes.core.map.MapRenderSignal.OTHER
import app.openhikes.core.map.MapRenderSignal.SETTLED
import app.openhikes.core.map.MapRenderSignal.SOURCE_FAILED
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.maplibre.compose.map.MapEvent

class MapRenderSignalTest {
    @Test
    fun aRasterStyleCountsAsDrawnOnlyAfterASettleWithNoFailedSource() = runTest {
        val seen = mutableListOf<MapRenderSignal>()
        flowOf(OTHER, SOURCE_FAILED, SETTLED, SOURCE_FAILED, SETTLED, OTHER, SETTLED, OTHER)
            .onEach { seen += it }
            .awaitCleanRender()
        // Two settles that followed failures were not enough; the third, clean one was.
        assertThat(seen.count { it == SETTLED }).isEqualTo(3)
        assertThat(seen.last()).isEqualTo(SETTLED)
    }

    @Test
    fun aMapThatNeverSettlesCleanlyIsNeverCountedAsDrawn() = runTest {
        val result = runCatching { flowOf(SOURCE_FAILED, SETTLED, SOURCE_FAILED, SETTLED).awaitCleanRender() }
        assertThat(result.exceptionOrNull()).isInstanceOf(NoSuchElementException::class.java)
    }

    @Test
    fun mapEventsBecomeTheSignalsTheWatchReads() {
        assertThat(MapEvent.Idle.toRenderSignal()).isEqualTo(SETTLED)
        assertThat(MapEvent.CameraMoved.toRenderSignal()).isEqualTo(OTHER)
        assertThat(MapEvent.StyleLoaded.toRenderSignal()).isEqualTo(OTHER)
    }
}
