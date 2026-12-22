package app.openhikes.core.map

import app.openhikes.core.data.ReliefHeightsAnswer
import app.openhikes.core.model.TileNetworkConditions
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.maplibre.compose.resource.MapResourceLoad
import org.maplibre.compose.sources.TileCoordinate
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The live map's four kinds of source after a short fault: the server turns requests away and then
 * answers them again, the phone counts as online throughout, and nobody touches the map.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FailedMapTileRetryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val tile = TileCoordinate(zoomLevel = 14, x = 8_550, y = 5_800)

    @Test
    fun aBasemapTileIsDrawnOnceItsServerAnswersAgain() = runTest {
        val fault = MapTileFault(this, folder.root)
        val source = FakeVectorSource(this, fault.basemap.askedAgainBy(fault.retries))
        assertDrawnAfterShortFault(fault, source)
    }

    @Test
    fun anExtrasTileIsDrawnOnceItsServerAnswersAgain() = runTest {
        val fault = MapTileFault(this, folder.root)
        val source = FakeVectorSource(this, fault.extras.askedAgainBy(fault.retries))
        assertDrawnAfterShortFault(fault, source)
    }

    @Test
    fun aNameTileIsDrawnOnceItsServerAnswersAgain() = runTest {
        val fault = MapTileFault(this, folder.root)
        val source = FakeVectorSource(this, fault.names().askedAgainBy(fault.retries))
        assertDrawnAfterShortFault(fault, source)
    }

    @Test
    fun aNameTileDrawnWithoutItsExtrasIsReplacedOnceTheyCanBeRead() = runTest {
        val fault = MapTileFault(this, folder.root)
        fault.answer = { url -> if ("extras" in url) MapTileFault.SERVER_ERROR else MapTileFault.OK }
        val names = fault.names()
        val source = FakeVectorSource(this, names.askedAgainBy(fault.retries))
        backgroundScope.launch {
            fault.retries.whileInSight {
                names.extrasRetries.collectInvalidations(isTileVisible = { true }, onInvalidate = source::invalidate)
            }
        }

        source.show(tile)
        advanceBy(10.seconds)
        assertThat(source.answers).isEqualTo(1)

        fault.answer = { MapTileFault.OK }
        advanceBy(2.minutes)
        assertThat(source.answers).isEqualTo(2)
        assertThat(fault.requests.filter { "extras" in it }).hasSize(2)

        advanceBy(30.minutes)
        assertThat(source.answers).isEqualTo(2)
    }

    @Test
    fun aReliefTileIsDrawnOnceItsSquaresCanBeRead() = runTest {
        val fault = MapTileFault(this, folder.root)
        val relief = fault.relief(readableOnline = { fault.answer("relief") == MapTileFault.OK })
        fault.answer = { MapTileFault.SERVER_ERROR }
        var drawn: MapResourceLoad? = null
        backgroundScope.launch { drawn = relief.loadUrl(RELIEF_URL) }

        advanceBy(10.seconds)
        assertThat(drawn).isNull()
        assertThat(fault.reliefReads).isEqualTo(1)

        fault.answer = { MapTileFault.OK }
        advanceBy(2.minutes)
        assertThat(drawn).isInstanceOf(MapResourceLoad.Bytes::class.java)
        assertThat(fault.reliefReads).isEqualTo(2)

        advanceBy(30.minutes)
        assertThat(fault.reliefReads).isEqualTo(2)
    }

    @Test
    fun aReliefTileMissingASquareIsNotDrawnWithItsGapWhileTheServerAsksToBeLeftAlone() = runTest {
        val fault = MapTileFault(this, folder.root)
        val pauseEnds = 10.minutes.inWholeMilliseconds
        var answersAgain = false
        val relief = fault.relief(
            unavailable = { tile ->
                ReliefHeightsAnswer.Unavailable(
                    partial = MapTileFault.slope(tile),
                    pausedForMillis = (pauseEnds - testScheduler.currentTime).takeIf { fault.reliefReads > 1 && it > 0 }
                )
            },
            readableOnline = { answersAgain && testScheduler.currentTime >= pauseEnds }
        )
        var drawn: MapResourceLoad? = null
        backgroundScope.launch { drawn = relief.loadUrl(RELIEF_URL) }

        advanceBy(9.minutes)
        // Asked once, and turned away by the pause once.
        assertThat(fault.reliefReads).isEqualTo(2)
        assertThat(drawn).isNull()

        answersAgain = true
        advanceBy(1.minutes + 1.seconds)
        assertThat((drawn as MapResourceLoad.Bytes).mustRevalidate).isFalse()
        assertThat(fault.reliefReads).isEqualTo(3)
    }

    @Test
    fun aServersRetryAfterIsWaitedOutEvenPastTheLongestDelay() = runTest {
        val fault = MapTileFault(this, folder.root)
        fault.answer = { MapTileFault.SERVER_ERROR }
        fault.retryAfter = 10.minutes
        val source = FakeVectorSource(this, fault.basemap.askedAgainBy(fault.retries))

        source.show(tile)
        advanceBy(1.seconds)
        assertThat(fault.requests).hasSize(1)

        fault.answer = { MapTileFault.OK }
        advanceBy(9.minutes)
        assertThat(fault.requests).hasSize(1)
        assertThat(source.drawn).isEmpty()

        advanceBy(1.minutes + 1.seconds)
        assertThat(fault.requests).hasSize(2)
        assertThat(source.drawn).containsExactly(tile)
    }

    @Test
    fun nothingIsAskedForWithDataSaverOn() = runTest {
        val fault = MapTileFault(this, folder.root)
        fault.answer = { MapTileFault.SERVER_ERROR }
        val source = FakeVectorSource(this, fault.basemap.askedAgainBy(fault.retries))
        source.show(tile)
        advanceBy(1.seconds)
        assertThat(source.waiting).containsExactly(tile)

        fault.policy.set(TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true))
        fault.answer = { MapTileFault.OK }
        advanceBy(30.minutes)

        assertThat(fault.requests).hasSize(1)
        // Left to the rule for a connection that comes back, which makes the sources anew.
        assertThat(source.failed).containsExactly(tile)
        fault.missing.connectionCameBack()
        assertThat(fault.missing.areDue.value).isTrue()
    }

    @Test
    fun aTileThatLeftTheViewIsNotAskedForAgain() = runTest {
        val fault = MapTileFault(this, folder.root)
        fault.answer = { MapTileFault.SERVER_ERROR }
        val source = FakeVectorSource(this, fault.basemap.askedAgainBy(fault.retries))
        source.show(tile)
        advanceBy(1.seconds)
        assertThat(source.waiting).containsExactly(tile)

        source.leave(tile)
        advanceBy(30.minutes)

        assertThat(fault.requests).hasSize(1)
    }

    @Test
    fun nothingIsAskedForWhileTheHikerSeesNoMap() = runTest {
        val fault = MapTileFault(this, folder.root)
        fault.answer = { MapTileFault.SERVER_ERROR }
        val source = FakeVectorSource(this, fault.basemap.askedAgainBy(fault.retries))
        source.show(tile)
        advanceBy(1.seconds)
        assertThat(source.waiting).containsExactly(tile)

        fault.inSight.cancel()
        fault.answer = { MapTileFault.OK }
        advanceBy(30.minutes)
        assertThat(fault.requests).hasSize(1)

        backgroundScope.launch { fault.retries.keepInSight() }
        testScheduler.runCurrent()
        assertThat(source.drawn).containsExactly(tile)
    }

    @Test
    fun aPictureOfTheMapHearsAtOnceThatATileFailed() = runTest {
        val fault = MapTileFault(this, folder.root)
        fault.answer = { MapTileFault.SERVER_ERROR }
        val source = FakeVectorSource(this, fault.basemap.askedAgainBy(null))

        source.show(tile)
        testScheduler.runCurrent()

        assertThat(source.failed).containsExactly(tile)
    }

    /** Requests are turned away for ten seconds, as in the fault first seen on a device. */
    private fun TestScope.assertDrawnAfterShortFault(fault: MapTileFault, source: FakeVectorSource) {
        fault.answer = { throw IOException("Connection refused") }
        source.show(tile)
        advanceBy(10.seconds)
        assertThat(source.drawn).isEmpty()
        val duringTheFault = fault.requests.size

        fault.answer = { MapTileFault.OK }
        advanceBy(45.seconds)
        // The archive's pause has not run out.
        assertThat(fault.requests).hasSize(duringTheFault)

        advanceBy(15.seconds)
        assertThat(source.drawn).containsExactly(tile)
        assertThat(source.failed).isEmpty()

        val toDrawIt = fault.requests.size
        advanceBy(30.minutes)
        assertThat(fault.requests).hasSize(toDrawIt)
    }

    private fun TestScope.advanceBy(duration: Duration) {
        testScheduler.advanceTimeBy(duration)
        testScheduler.runCurrent()
    }

    private companion object {
        const val RELIEF_URL = "openhikes-relief://shade/light/r1_g0/14/8550/5800.png"
    }
}
