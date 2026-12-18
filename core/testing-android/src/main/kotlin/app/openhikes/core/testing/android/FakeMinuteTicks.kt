package app.openhikes.core.testing.android

import app.openhikes.core.location.MinuteTicks
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart

/** [MinuteTicks] a test turns by hand with [tick], counting who listens. */
@Singleton
class FakeMinuteTicks @Inject constructor() : MinuteTicks {
    private val minutes = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    private val listenerCount = MutableStateFlow(0)

    /** How many collectors listen now: the system broadcast is registered only while one does. */
    val listeners: StateFlow<Int> = listenerCount.asStateFlow()

    override val ticks: Flow<Unit> = minutes
        .onStart { listenerCount.value += 1 }
        .onCompletion { listenerCount.value -= 1 }

    fun tick() {
        minutes.tryEmit(Unit)
    }
}
