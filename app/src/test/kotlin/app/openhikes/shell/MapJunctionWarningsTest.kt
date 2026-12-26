package app.openhikes.shell

import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.android.FakeTrailWalkController
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapJunctionWarningsTest {
    private val controller = FakeTrailWalkController()
    private val trail = HikeId("ridge-loop")

    @Test
    fun onlyAStartedWalkOffersWarningsAndAnOldTapCannotChangeAnotherWalk() = runTest {
        val warnings = observeWarnings()
        assertThat(controller.sessionState.value.junctionWarningsWalk).isNull()
        controller.startByHand(trail)
        val session = controller.sessionState.value
        val walk = checkNotNull(session.junctionWarningsWalk)
        assertThat(session.copy(isLocationConfirmed = false).junctionWarningsWalk).isNull()
        assertThat(session.copy(isJunctionWarningsOffered = false).junctionWarningsWalk).isNull()

        controller.pause()
        assertThat(controller.sessionState.value.junctionWarningsWalk).isEqualTo(walk)
        warnings.toggle(walk)
        runCurrent()
        assertThat(warnings.shown.value).isTrue()
        controller.resume()
        assertThat(controller.sessionState.value.isJunctionWarningsEnabled).isTrue()

        controller.endWalk()
        assertThat(controller.sessionState.value.junctionWarningsWalk).isNull()
        controller.startByHand(trail)
        warnings.toggle(walk)
        runCurrent()
        assertThat(controller.junctionWarningsSaves).containsExactly(true)
        assertThat(warnings.shown.value).isTrue()
    }

    @Test
    fun aSlowSaveCanBeReversedBeforeItReachesTheWalk() = runTest {
        val warnings = observeWarnings()
        controller.startByHand(trail)
        val walk = checkNotNull(controller.sessionState.value.junctionWarningsWalk)
        val gate = CompletableDeferred<Unit>()
        controller.junctionWarningsGate = gate

        warnings.toggle(walk)
        runCurrent()
        assertThat(warnings.shown.value).isTrue()
        assertThat(controller.sessionState.value.isJunctionWarningsEnabled).isFalse()
        warnings.toggle(walk)
        runCurrent()
        assertThat(warnings.shown.value).isFalse()

        gate.complete(Unit)
        runCurrent()
        assertThat(warnings.shown.value).isFalse()
        assertThat(controller.sessionState.value.isJunctionWarningsEnabled).isFalse()
        assertThat(controller.junctionWarningsSaves).containsExactly(true, false).inOrder()
        assertThat(warnings.saveFailed.value).isFalse()
    }

    @Test
    fun aFailedSaveRestoresTheStoredChoiceAndCanBeRetried() = runTest {
        val warnings = observeWarnings()
        controller.startByHand(trail)
        val walk = checkNotNull(controller.sessionState.value.junctionWarningsWalk)
        controller.nextJunctionWarningsSaveFails = true
        warnings.toggle(walk)
        runCurrent()
        assertThat(warnings.shown.value).isFalse()
        assertThat(warnings.saveFailed.value).isTrue()
        assertThat(controller.sessionState.value.isRunning).isTrue()

        warnings.retry()
        runCurrent()
        assertThat(warnings.shown.value).isTrue()
        assertThat(warnings.saveFailed.value).isFalse()
        assertThat(controller.junctionWarningsSaves).containsExactly(true)

        controller.setJunctionWarningsEnabled(false)
        runCurrent()
        assertThat(warnings.shown.value).isFalse()
    }

    private fun TestScope.observeWarnings(): MapJunctionWarnings {
        val warnings = MapJunctionWarnings(controller, backgroundScope, backgroundScope)
        warnings.shown.launchIn(backgroundScope)
        warnings.saveFailed.launchIn(backgroundScope)
        return warnings
    }
}
