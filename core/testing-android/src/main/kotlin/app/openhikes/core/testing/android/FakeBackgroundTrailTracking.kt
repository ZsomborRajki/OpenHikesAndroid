package app.openhikes.core.testing.android

import app.openhikes.core.location.BackgroundTrailTracking
import app.openhikes.core.model.TrailArming
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * [BackgroundTrailTracking] whose arming a test sets directly, counting the times the screen asked
 * for Android's grant to be read again.
 */
class FakeBackgroundTrailTracking(initial: TrailArming = TrailArming()) : BackgroundTrailTracking {
    private val armingFlow = MutableStateFlow(initial)

    override val arming: StateFlow<TrailArming> = armingFlow.asStateFlow()

    var refreshCount: Int = 0
        private set

    fun setArming(arming: TrailArming) {
        armingFlow.value = arming
    }

    override fun refreshAccess() {
        refreshCount += 1
    }
}
