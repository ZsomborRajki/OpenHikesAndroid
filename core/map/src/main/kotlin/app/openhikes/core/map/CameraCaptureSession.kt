package app.openhikes.core.map

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.openhikes.core.common.photos.PhotoByteBudget
import app.openhikes.core.data.CameraCaptureTempStore
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class PendingCameraLaunch(
    val captureId: String,
    val hikeId: String,
    val placeId: String?,
    val filePath: String,
    /** How far the wall clock was ahead of elapsed realtime as the camera opened. */
    val clockOffsetMillis: Long? = null
)

/**
 * A photo the camera app handed back.
 *
 * @property clockChanged the device's wall clock was changed while the camera was open. The shutter
 * time the photo carries may then be on either clock, so it says nothing sure about where on a trail
 * the photo was taken.
 */
@Serializable
data class AcceptedCameraCapture(
    val captureId: String,
    val hikeId: String,
    val placeId: String?,
    val filePath: String,
    val capturedAtEpochMillis: Long,
    val clockChanged: Boolean = false
)

@Serializable
internal data class SavedCameraCaptureState(
    val pendingLaunch: PendingCameraLaunch? = null,
    val acceptedCaptures: List<AcceptedCameraCapture> = emptyList()
)

sealed interface CameraCaptureDelivery {
    val capture: AcceptedCameraCapture

    data class Succeeded(override val capture: AcceptedCameraCapture, val bytes: ByteArray) : CameraCaptureDelivery {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Succeeded) return false
            return capture == other.capture && bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int = 31 * capture.hashCode() + bytes.contentHashCode()
    }

    data class Failed(override val capture: AcceptedCameraCapture) : CameraCaptureDelivery
}

data class CameraCaptureTarget(val hikeId: String, val placeId: String?)

/**
 * Configuration-surviving ViewModel owner for accepted camera captures.
 */
class CameraCaptureSessionViewModel : ViewModel() {
    internal val session = CameraCaptureSessionOwner(scope = viewModelScope)

    override fun onCleared() {
        session.clearOwnedCaptures()
    }
}

@Suppress("TooManyFunctions")
internal class CameraCaptureSessionOwner(private val scope: CoroutineScope) {
    private val inFlightIds = HashSet<String>()
    private val handledIds = HashSet<String>()
    private val activeLaunchIds = HashSet<String>()
    private val ownedFilesById = LinkedHashMap<String, File>()
    private var tempStore: CameraCaptureTempStore? = null
    private var countLaunchesAsBusy: Boolean = false

    private val pendingDeliveriesFlow = MutableStateFlow<List<CameraCaptureDelivery>>(emptyList())
    val pendingDeliveries: StateFlow<List<CameraCaptureDelivery>> = pendingDeliveriesFlow.asStateFlow()

    private val isBusyFlow = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = isBusyFlow.asStateFlow()

    fun configure(busyWhileCameraOpen: Boolean, store: CameraCaptureTempStore?) {
        countLaunchesAsBusy = busyWhileCameraOpen
        if (tempStore !== store) {
            tempStore = store
            store?.let { activeStore ->
                ownedFilesById.values.forEach(activeStore::markActive)
            }
        }
        updateBusy()
    }

    fun registerLaunch(captureId: String, file: File) {
        ownedFilesById[captureId] = file
        tempStore?.markActive(file)
        activeLaunchIds.add(captureId)
        updateBusy()
    }

    fun restorePendingLaunch(launch: PendingCameraLaunch) {
        val alreadyOwned = launch.captureId in handledIds ||
            launch.captureId in inFlightIds ||
            launch.captureId in activeLaunchIds ||
            pendingDeliveriesFlow.value.any { it.capture.captureId == launch.captureId }
        if (alreadyOwned) return
        val file = File(launch.filePath)
        ownedFilesById[launch.captureId] = file
        tempStore?.markActive(file)
        activeLaunchIds.add(launch.captureId)
        updateBusy()
    }

    fun cancelLaunch(captureId: String, file: File) {
        activeLaunchIds.remove(captureId)
        handledIds.add(captureId)
        deleteAndReleaseFile(captureId, file)
        updateBusy()
    }

    fun acceptCapture(capture: AcceptedCameraCapture, fileReader: suspend (File) -> ByteArray?) {
        activeLaunchIds.remove(capture.captureId)
        val alreadyOwned = capture.captureId in inFlightIds ||
            capture.captureId in handledIds ||
            pendingDeliveriesFlow.value.any { it.capture.captureId == capture.captureId }
        if (alreadyOwned) {
            updateBusy()
            return
        }
        val file = File(capture.filePath)
        ownedFilesById[capture.captureId] = file
        tempStore?.markActive(file)
        startRead(capture, file, fileReader)
    }

    fun recoverAcceptedCaptures(
        accepted: List<AcceptedCameraCapture>,
        fileReader: suspend (File) -> ByteArray?
    ): Set<String> {
        val pruneIds = HashSet<String>()
        for (capture in accepted) {
            val id = capture.captureId
            when {
                id in handledIds -> pruneIds.add(id)
                id in inFlightIds || pendingDeliveriesFlow.value.any { it.capture.captureId == id } -> Unit
                else -> {
                    val file = File(capture.filePath)
                    if (file.isFile && file.length() > 0L) {
                        acceptCapture(capture, fileReader)
                    } else {
                        deleteAndReleaseFile(id, file)
                        pendingDeliveriesFlow.update { it + CameraCaptureDelivery.Failed(capture) }
                        updateBusy()
                    }
                }
            }
        }
        return pruneIds
    }

    fun consumeDelivery(captureId: String): CameraCaptureDelivery? {
        val current = pendingDeliveriesFlow.value
        val delivery = current.firstOrNull { it.capture.captureId == captureId }
        return if (delivery != null && handledIds.add(captureId)) {
            pendingDeliveriesFlow.value = current.filterNot { it.capture.captureId == captureId }
            updateBusy()
            delivery
        } else {
            null
        }
    }

    fun finishDeliveryHandoff(capture: AcceptedCameraCapture) {
        val file = ownedFilesById[capture.captureId] ?: File(capture.filePath)
        deleteAndReleaseFile(capture.captureId, file)
    }

    fun clearOwnedCaptures() {
        ownedFilesById.values.forEach { file ->
            tempStore?.unmarkActive(file)
            runCatching { file.delete() }
        }
        ownedFilesById.clear()
        activeLaunchIds.clear()
        inFlightIds.clear()
    }

    private fun startRead(capture: AcceptedCameraCapture, file: File, fileReader: suspend (File) -> ByteArray?) {
        inFlightIds.add(capture.captureId)
        updateBusy()
        scope.launch {
            try {
                val bytes = fileReader(file)?.takeIf { it.isNotEmpty() }
                inFlightIds.remove(capture.captureId)
                if (bytes != null) {
                    // Keep the temp original on disk until the handoff callback receives its bytes.
                    pendingDeliveriesFlow.update { it + CameraCaptureDelivery.Succeeded(capture, bytes) }
                } else {
                    failRead(capture, file)
                }
            } catch (cancelled: CancellationException) {
                if (!currentCoroutineContext().isActive) {
                    inFlightIds.remove(capture.captureId)
                    throw cancelled
                }
                failRead(capture, file)
            } catch (_: IOException) {
                failRead(capture, file)
            } catch (_: SecurityException) {
                failRead(capture, file)
            } catch (_: IllegalStateException) {
                failRead(capture, file)
            } catch (_: IllegalArgumentException) {
                failRead(capture, file)
            } finally {
                updateBusy()
            }
        }
    }

    private fun failRead(capture: AcceptedCameraCapture, file: File) {
        inFlightIds.remove(capture.captureId)
        deleteAndReleaseFile(capture.captureId, file)
        pendingDeliveriesFlow.update { it + CameraCaptureDelivery.Failed(capture) }
    }

    private fun deleteAndReleaseFile(captureId: String, file: File) {
        ownedFilesById.remove(captureId)
        tempStore?.unmarkActive(file)
        runCatching { file.delete() }
    }

    private fun updateBusy() {
        val launchBusy = countLaunchesAsBusy && activeLaunchIds.isNotEmpty()
        isBusyFlow.value = launchBusy || inFlightIds.isNotEmpty() || pendingDeliveriesFlow.value.isNotEmpty()
    }
}

private val SavedCameraCaptureStateSaver: Saver<SavedCameraCaptureState, String> = Saver(
    save = { state -> Json.encodeToString(state) },
    restore = { encoded ->
        runCatching { Json.decodeFromString<SavedCameraCaptureState>(encoded) }
            .getOrDefault(SavedCameraCaptureState())
    }
)

@Suppress("InjectDispatcher")
suspend fun defaultReadCameraCaptureBytes(file: File, maxBytes: Int = PhotoByteBudget.MAX_PHOTO_BYTES): ByteArray? =
    CameraCaptureTempStore.readCaptureBytes(
        file = file,
        ioDispatcher = Dispatchers.IO,
        maxBytes = maxBytes
    )

private const val CAMERA_SESSION_VIEWMODEL_PREFIX = "camera-capture-session"

/** A smaller correction of the clock moves a hiker by less than GPS is unsure of anyway. */
private const val CLOCK_CHANGE_TOLERANCE_MILLIS = 5_000L

private class CameraBusyTracker(val hadReported: MutableState<Boolean>, val lastSynced: MutableState<Boolean?>)

@Suppress("LongParameterList") // One per seam the launcher takes.
private class CameraCaptureRuntime(
    val session: CameraCaptureSessionOwner,
    val savedStateHolder: MutableState<SavedCameraCaptureState>,
    val busyTracker: CameraBusyTracker,
    val onBusyChanged: State<(Boolean) -> Unit>,
    val onCaptured: State<(AcceptedCameraCapture, ByteArray) -> Unit>,
    val onFailed: State<() -> Unit>,
    val fileReader: State<suspend (File) -> ByteArray?>,
    val clockMillis: State<() -> Long>,
    val clockOffsetMillis: State<() -> Long>
)

@Suppress("LongParameterList")
@Composable
fun rememberCameraCaptureLauncher(
    ownerKey: String,
    filePrefix: String,
    busyWhileCameraOpen: Boolean,
    onBusyChanged: (Boolean) -> Unit,
    onCaptured: (AcceptedCameraCapture, ByteArray) -> Unit,
    onFailed: () -> Unit,
    tempStore: CameraCaptureTempStore? = null,
    fileReader: (suspend (File) -> ByteArray?)? = null,
    clockMillisProvider: () -> Long = { System.currentTimeMillis() },
    clockOffsetMillisProvider: () -> Long = { System.currentTimeMillis() - SystemClock.elapsedRealtime() },
    uriProvider: (Context, File) -> Uri = { ctx, file ->
        FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
    },
    sessionViewModel: CameraCaptureSessionViewModel = viewModel(key = "$CAMERA_SESSION_VIEWMODEL_PREFIX:$ownerKey")
): (CameraCaptureTarget) -> Unit {
    val context = LocalContext.current
    val runtime = rememberCameraCaptureRuntime(
        ownerKey = ownerKey,
        busyWhileCameraOpen = busyWhileCameraOpen,
        tempStore = tempStore,
        onBusyChanged = onBusyChanged,
        onCaptured = onCaptured,
        onFailed = onFailed,
        fileReader = fileReader,
        clockMillisProvider = clockMillisProvider,
        clockOffsetMillisProvider = clockOffsetMillisProvider,
        session = sessionViewModel.session
    )
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        handleTakePictureResult(success = success, runtime = runtime)
    }

    CameraCaptureEffects(runtime = runtime)

    return remember(
        context,
        runtime,
        cameraLauncher,
        ownerKey,
        filePrefix,
        busyWhileCameraOpen,
        uriProvider,
        tempStore
    ) {
        { target ->
            launchCameraCapture(
                context = context,
                target = target,
                filePrefix = filePrefix,
                busyWhileCameraOpen = busyWhileCameraOpen,
                tempStore = tempStore,
                uriProvider = uriProvider,
                cameraLauncher = cameraLauncher,
                runtime = runtime
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun rememberCameraCaptureRuntime(
    ownerKey: String,
    busyWhileCameraOpen: Boolean,
    tempStore: CameraCaptureTempStore?,
    onBusyChanged: (Boolean) -> Unit,
    onCaptured: (AcceptedCameraCapture, ByteArray) -> Unit,
    onFailed: () -> Unit,
    fileReader: (suspend (File) -> ByteArray?)?,
    clockMillisProvider: () -> Long,
    clockOffsetMillisProvider: () -> Long,
    session: CameraCaptureSessionOwner
): CameraCaptureRuntime {
    session.configure(busyWhileCameraOpen = busyWhileCameraOpen, store = tempStore)
    val savedStateHolder = rememberSaveable(ownerKey, stateSaver = SavedCameraCaptureStateSaver) {
        mutableStateOf(SavedCameraCaptureState())
    }
    val hadReportedBusyState = rememberSaveable(ownerKey) { mutableStateOf(false) }
    val lastSyncedBusyState = remember(session) { mutableStateOf<Boolean?>(null) }
    val resolvedReader = remember(tempStore, fileReader) {
        fileReader ?: tempStore?.let { store -> { file -> store.readBytes(file) } }
            ?: { file -> defaultReadCameraCaptureBytes(file) }
    }
    val onBusyState = rememberUpdatedState(onBusyChanged)
    val onCapturedState = rememberUpdatedState(onCaptured)
    val onFailedState = rememberUpdatedState(onFailed)
    val readerState = rememberUpdatedState(resolvedReader)
    val clockState = rememberUpdatedState(clockMillisProvider)
    val clockOffsetState = rememberUpdatedState(clockOffsetMillisProvider)
    return remember(session, savedStateHolder, hadReportedBusyState, lastSyncedBusyState) {
        CameraCaptureRuntime(
            session = session,
            savedStateHolder = savedStateHolder,
            busyTracker = CameraBusyTracker(hadReported = hadReportedBusyState, lastSynced = lastSyncedBusyState),
            onBusyChanged = onBusyState,
            onCaptured = onCapturedState,
            onFailed = onFailedState,
            fileReader = readerState,
            clockMillis = clockState,
            clockOffsetMillis = clockOffsetState
        )
    }
}

@Suppress("LongParameterList")
private fun launchCameraCapture(
    context: Context,
    target: CameraCaptureTarget,
    filePrefix: String,
    busyWhileCameraOpen: Boolean,
    tempStore: CameraCaptureTempStore?,
    uriProvider: (Context, File) -> Uri,
    cameraLauncher: ManagedActivityResultLauncher<Uri, Boolean>,
    runtime: CameraCaptureRuntime
) {
    val file = tempStore?.createCaptureFile(filePrefix)
        ?: CameraCaptureTempStore.createTempFile(context.cacheDir, filePrefix)
    val captureId = UUID.randomUUID().toString()
    runtime.savedStateHolder.value.pendingLaunch?.let { previous ->
        runtime.session.cancelLaunch(previous.captureId, File(previous.filePath))
    }
    runtime.session.registerLaunch(captureId, file)
    if (busyWhileCameraOpen) {
        syncBusyState(runtime)
    }
    runtime.savedStateHolder.value = runtime.savedStateHolder.value.copy(
        pendingLaunch = PendingCameraLaunch(
            captureId = captureId,
            hikeId = target.hikeId,
            placeId = target.placeId,
            filePath = file.absolutePath,
            clockOffsetMillis = runtime.clockOffsetMillis.value()
        )
    )
    runCatching {
        val uri = uriProvider(context, file)
        cameraLauncher.launch(uri)
    }.onFailure {
        runtime.savedStateHolder.value = runtime.savedStateHolder.value.copy(pendingLaunch = null)
        runtime.session.cancelLaunch(captureId, file)
        syncBusyState(runtime)
        runtime.onFailed.value()
    }
}

private fun handleTakePictureResult(success: Boolean, runtime: CameraCaptureRuntime) {
    val launch = runtime.savedStateHolder.value.pendingLaunch ?: return
    if (!success) {
        runtime.savedStateHolder.value = runtime.savedStateHolder.value.copy(pendingLaunch = null)
        runtime.session.cancelLaunch(launch.captureId, File(launch.filePath))
        syncBusyState(runtime)
        return
    }
    val accepted = AcceptedCameraCapture(
        captureId = launch.captureId,
        hikeId = launch.hikeId,
        placeId = launch.placeId,
        filePath = launch.filePath,
        capturedAtEpochMillis = runtime.clockMillis.value(),
        clockChanged = launch.clockOffsetMillis?.let { opened ->
            abs(runtime.clockOffsetMillis.value() - opened) > CLOCK_CHANGE_TOLERANCE_MILLIS
        } == true
    )
    runtime.savedStateHolder.value = runtime.savedStateHolder.value.copy(
        pendingLaunch = null,
        acceptedCaptures = runtime.savedStateHolder.value.acceptedCaptures + accepted
    )
    runtime.session.acceptCapture(accepted, runtime.fileReader.value)
    syncBusyState(runtime)
}

@Composable
private fun CameraCaptureEffects(runtime: CameraCaptureRuntime) {
    val savedState = runtime.savedStateHolder.value
    LaunchedEffect(runtime.session, savedState.pendingLaunch) {
        savedState.pendingLaunch?.let(runtime.session::restorePendingLaunch)
    }

    LaunchedEffect(runtime.session, savedState.acceptedCaptures) {
        if (savedState.acceptedCaptures.isEmpty()) return@LaunchedEffect
        val handled = runtime.session.recoverAcceptedCaptures(savedState.acceptedCaptures) { file ->
            runtime.fileReader.value(file)
        }
        if (handled.isNotEmpty()) {
            val latest = runtime.savedStateHolder.value
            runtime.savedStateHolder.value = latest.copy(
                acceptedCaptures = latest.acceptedCaptures.filterNot { it.captureId in handled }
            )
        }
    }

    val pendingDeliveries by runtime.session.pendingDeliveries.collectAsStateWithLifecycle()
    LaunchedEffect(runtime.session, pendingDeliveries) {
        for (candidate in pendingDeliveries) {
            val delivery = runtime.session.consumeDelivery(candidate.capture.captureId) ?: continue
            deliverCaptureOutcome(delivery = delivery, runtime = runtime)
        }
    }

    LaunchedEffect(runtime.session) {
        runtime.session.isBusy.collect {
            syncBusyState(runtime)
        }
    }
}

private fun deliverCaptureOutcome(delivery: CameraCaptureDelivery, runtime: CameraCaptureRuntime) {
    val latest = runtime.savedStateHolder.value
    runtime.savedStateHolder.value = latest.copy(
        acceptedCaptures = latest.acceptedCaptures.filterNot { it.captureId == delivery.capture.captureId }
    )
    when (delivery) {
        is CameraCaptureDelivery.Succeeded -> {
            runtime.onCaptured.value(delivery.capture, delivery.bytes)
            runtime.session.finishDeliveryHandoff(delivery.capture)
            syncBusyState(runtime)
        }
        is CameraCaptureDelivery.Failed -> {
            runtime.session.finishDeliveryHandoff(delivery.capture)
            syncBusyState(runtime)
            runtime.onFailed.value()
        }
    }
}

private fun syncBusyState(runtime: CameraCaptureRuntime) {
    val liveBusy = runtime.session.isBusy.value
    val tracker = runtime.busyTracker
    if (liveBusy) {
        if (tracker.lastSynced.value != true) {
            tracker.hadReported.value = true
            tracker.lastSynced.value = true
            runtime.onBusyChanged.value(true)
        }
    } else if (tracker.hadReported.value || tracker.lastSynced.value == true) {
        tracker.hadReported.value = false
        tracker.lastSynced.value = false
        runtime.onBusyChanged.value(false)
    }
}
