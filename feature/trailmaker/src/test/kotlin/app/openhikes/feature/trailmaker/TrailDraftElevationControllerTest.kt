package app.openhikes.feature.trailmaker

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.testing.FakeRouteElevationSource
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

class TrailDraftElevationControllerTest {
    @Test
    fun aMeasurementInterruptedByClosingStartsAgainOnTheSameRoute() = runTest {
        val engine = TrailDraftEngine().apply {
            setSnapsToPaths(false)
            append(GeoCoordinate(47.0, 12.0))
            append(GeoCoordinate(47.01, 12.0))
        }
        val gate = CompletableDeferred<Unit>()
        val source = FakeRouteElevationSource(cannedHeights = listOf(400.0, 500.0)).also { it.gate = gate }
        var editing = true
        val controller = TrailDraftElevationController(
            scope = this,
            engine = engine,
            elevationSource = source,
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            canMutateDraft = { editing },
            settleMillis = 0L,
            onStateChanged = {},
            onHeightsLanded = {}
        )
        controller.refresh()
        testScheduler.runCurrent()
        assertThat(controller.isMeasuring).isTrue()

        editing = false
        gate.complete(Unit)
        testScheduler.runCurrent()
        assertThat(controller.isMeasuring).isFalse()
        assertThat(controller.summary).isNull()

        editing = true
        controller.refresh()
        testScheduler.runCurrent()
        assertThat(source.requestCount).isEqualTo(2)
        assertThat(controller.summary).isNotNull()
    }
}
