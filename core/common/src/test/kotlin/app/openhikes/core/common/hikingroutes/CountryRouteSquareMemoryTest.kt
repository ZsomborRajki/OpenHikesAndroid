package app.openhikes.core.common.hikingroutes

import app.openhikes.core.model.RouteSquareGrid
import app.openhikes.core.model.RouteSquareLevel
import app.openhikes.core.testing.CountryRouteSquareFixture
import com.google.common.truth.Truth.assertThat
import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import org.junit.Test

/**
 * What the overview square of a crowded country costs in memory. A map zoomed out over southern
 * Germany reads a dozen of them, which ran a phone with a 192 MB heap out of it.
 */
class CountryRouteSquareMemoryTest {
    @Test
    fun aCrowdedSquareIsReadWithoutAnObjectForEveryPointAndAListForEveryWay() {
        val bytes = CountryRouteSquareFixture.square(south = 46, west = 8).encode()
        RouteSquareFile.decode(bytes)

        val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val before = threads.currentThreadAllocatedBytes
        val file = RouteSquareFile.decode(bytes)
        val allocated = threads.currentThreadAllocatedBytes - before

        assertThat(file.lines).hasSize(CountryRouteSquareFixture.WAY_COUNT)
        assertThat(allocated / CountryRouteSquareFixture.WAY_COUNT).isLessThan(MOST_BYTES_PER_WAY)
    }

    @Test
    fun aCrowdedSquareReadsBackAsItWasWrittenAndItsWaysAreJoinedIntoLines() {
        val written = CountryRouteSquareFixture.square(south = 46, west = 8)
        val read = RouteSquareFile.decode(written.encode())
        assertThat(read == written).isTrue()

        val drawn = DrawnRouteSquare.from(read, RouteSquareGrid.square(RouteSquareLevel.OVERVIEW, 47.0, 9.0))
        assertThat(drawn.lines).hasSize(CountryRouteSquareFixture.LINE_COUNT)
        assertThat(drawn.lines.map { it.size }.toSet()).containsExactly(6)
    }

    private companion object {
        /** A way's line, its place in the list, and its two points; it was 253 with an object for each. */
        const val MOST_BYTES_PER_WAY = 170L
    }
}
