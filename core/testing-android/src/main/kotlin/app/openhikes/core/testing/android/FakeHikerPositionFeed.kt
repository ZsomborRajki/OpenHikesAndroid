package app.openhikes.core.testing.android

import app.openhikes.core.location.HikerPositionFeed
import app.openhikes.core.model.HikerPosition
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart

/**
 * Deterministic [HikerPositionFeed] fake: tests place the hiker with [emit] and can assert that
 * the map stops listening when it leaves the foreground through [activeCollectorCount].
 */
@Singleton
class FakeHikerPositionFeed @Inject constructor() : HikerPositionFeed {
    private val positionFlow = MutableStateFlow<HikerPosition?>(null)
    private val collectorCount = MutableStateFlow(0)

    override val position: Flow<HikerPosition?> = positionFlow
        .onStart { collectorCount.value += 1 }
        .onCompletion { collectorCount.value -= 1 }

    val activeCollectorCount: Int
        get() = collectorCount.value

    fun emit(position: HikerPosition?) {
        positionFlow.value = position
    }
}
