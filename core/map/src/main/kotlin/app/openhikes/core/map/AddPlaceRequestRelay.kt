package app.openhikes.core.map

import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Carries a sheet screen's *Add Place* tap to the map shell.
 *
 * Where a new place starts depends on what the map is showing: the camera center once the hiker
 * has moved it, otherwise the scrubbed point or the middle of the route, or the latest fix while
 * recording. Only the shell knows all of that, and `:feature:*` modules cannot depend on it, so a
 * screen posts a request here and the shell opens the placement screen and consumes it.
 */
@Singleton
class AddPlaceRequestRelay @Inject constructor() {
    private val tokenGenerator = AtomicLong(0L)
    private val pendingRequestFlow = MutableStateFlow<Long?>(null)

    /** Token of a request the shell has not handled yet, or `null`. */
    val pendingRequest: StateFlow<Long?> = pendingRequestFlow.asStateFlow()

    fun requestAddPlace() {
        pendingRequestFlow.value = tokenGenerator.incrementAndGet()
    }

    fun consume(token: Long) {
        pendingRequestFlow.compareAndSet(token, null)
    }
}
