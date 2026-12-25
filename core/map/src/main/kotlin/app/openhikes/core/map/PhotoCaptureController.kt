package app.openhikes.core.map

import app.openhikes.core.data.CameraCaptureTempStore
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Target hike/place and dynamic trail anchor claimed by the deepest photo-capable screen.
 */
data class PhotoCaptureSubject(
    val routeKey: Any,
    val depth: Int,
    val hikeId: HikeId,
    val placeId: String? = null,
    val anchorProvider: (shutterEpochMillis: Long?) -> GeoCoordinate? = { null }
)

/**
 * Source of a user-initiated photo capture or import action.
 */
enum class PhotoCaptureRequestKind {
    CAMERA,
    LIBRARY
}

/**
 * One-shot capture/picker request routed from the owning screen to the shell's
 * `TakePicture` / `PickMultipleVisualMedia` launcher host.
 */
data class PhotoCaptureRequest(val token: Long, val kind: PhotoCaptureRequestKind, val subject: PhotoCaptureSubject)

/**
 * User-visible alert surfaced when capture storage or library import fails.
 */
enum class PhotoCaptureAlert {
    CAMERA_SAVE_FAILED,
    LIBRARY_IMPORT_FAILED
}

/**
 * The deepest photo-capable screen owns camera and library requests. A request keeps its
 * original subject even if another screen takes ownership before the launcher returns.
 */
@Singleton
class PhotoCaptureController {
    val tempStore: CameraCaptureTempStore?

    @Inject
    constructor(tempStore: CameraCaptureTempStore) {
        this.tempStore = tempStore
    }

    constructor() {
        this.tempStore = null
    }

    private val lock = Any()
    private val tokenGenerator = AtomicLong(0L)
    private val subjectsByRoute = LinkedHashMap<Any, PhotoCaptureSubject>()
    private val lastKnownDepthByKey = HashMap<Any, Int>()
    private var activeSubject: PhotoCaptureSubject? = null
    private val pendingRequestFlow = MutableStateFlow<PhotoCaptureRequest?>(null)
    private val alertFlow = MutableStateFlow<PhotoCaptureAlert?>(null)
    private val isBusyFlow = MutableStateFlow(false)
    private val busyTokens = HashSet<Long>()
    private val importCancellationEpochFlow = MutableStateFlow(0L)

    val pendingRequest: StateFlow<PhotoCaptureRequest?> = pendingRequestFlow.asStateFlow()
    val alert: StateFlow<PhotoCaptureAlert?> = alertFlow.asStateFlow()
    val isBusy: StateFlow<Boolean> = isBusyFlow.asStateFlow()
    val importCancellationEpoch: StateFlow<Long> = importCancellationEpochFlow.asStateFlow()

    fun registerSubject(subject: PhotoCaptureSubject) {
        synchronized(lock) {
            val resolvedDepth = lastKnownDepthByKey[subject.routeKey] ?: subject.depth
            subjectsByRoute[subject.routeKey] = subject.copy(depth = resolvedDepth)
            recomputeLocked()
        }
    }

    fun releaseSubject(routeKey: Any) {
        synchronized(lock) {
            if (subjectsByRoute.remove(routeKey) != null) {
                recomputeLocked()
            }
        }
    }

    fun syncBackStack(activeKeysInOrder: List<Any>) {
        synchronized(lock) {
            lastKnownDepthByKey.clear()
            activeKeysInOrder.forEachIndexed { index, key ->
                lastKnownDepthByKey[key] = index
            }
            val iterator = subjectsByRoute.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val newDepth = lastKnownDepthByKey[entry.key]
                if (newDepth == null) {
                    iterator.remove()
                } else if (entry.value.depth != newDepth) {
                    entry.setValue(entry.value.copy(depth = newDepth))
                }
            }
            recomputeLocked()
            if (activeKeysInOrder.size <= 1) {
                importCancellationEpochFlow.value += 1L
            }
        }
    }

    fun subjectFor(hikeId: HikeId, placeId: String?): PhotoCaptureSubject? = synchronized(lock) {
        subjectsByRoute.values
            .filter { it.hikeId == hikeId && it.placeId == placeId }
            .maxByOrNull { it.depth }
    }

    fun requestCamera(explicitSubject: PhotoCaptureSubject? = null): Boolean =
        enqueueRequest(PhotoCaptureRequestKind.CAMERA, explicitSubject)

    fun requestLibrary(explicitSubject: PhotoCaptureSubject? = null): Boolean =
        enqueueRequest(PhotoCaptureRequestKind.LIBRARY, explicitSubject)

    fun consumeRequest(token: Long) {
        synchronized(lock) {
            if (pendingRequestFlow.value?.token == token) {
                pendingRequestFlow.value = null
            }
        }
    }

    fun acquireBusyToken(): Long = synchronized(lock) {
        val token = tokenGenerator.incrementAndGet()
        busyTokens.add(token)
        updateBusyLocked()
        token
    }

    fun releaseBusyToken(token: Long) {
        synchronized(lock) {
            if (busyTokens.remove(token)) {
                updateBusyLocked()
            }
        }
    }

    private fun updateBusyLocked() {
        isBusyFlow.value = busyTokens.isNotEmpty()
    }

    fun showAlert(alert: PhotoCaptureAlert) {
        alertFlow.value = alert
    }

    fun dismissAlert() {
        alertFlow.value = null
    }

    private fun enqueueRequest(kind: PhotoCaptureRequestKind, explicitSubject: PhotoCaptureSubject?): Boolean {
        synchronized(lock) {
            val target = explicitSubject ?: activeSubject ?: return false
            pendingRequestFlow.value = PhotoCaptureRequest(
                token = tokenGenerator.incrementAndGet(),
                kind = kind,
                subject = target
            )
            return true
        }
    }

    private fun recomputeLocked() {
        var winner: PhotoCaptureSubject? = null
        for (subject in subjectsByRoute.values) {
            val current = winner
            if (current == null || subject.depth >= current.depth) {
                winner = subject
            }
        }
        activeSubject = winner
    }
}
