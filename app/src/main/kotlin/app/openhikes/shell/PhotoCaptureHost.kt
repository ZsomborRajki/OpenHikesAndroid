package app.openhikes.shell

import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.R
import app.openhikes.core.data.CameraCaptureTempStore
import app.openhikes.core.map.CameraCaptureTarget
import app.openhikes.core.map.PhotoCaptureAlert
import app.openhikes.core.map.PhotoCaptureRequest
import app.openhikes.core.map.PhotoCaptureRequestKind
import app.openhikes.core.map.rememberCameraCaptureLauncher
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.picker.launchPicker
import java.io.File
import kotlinx.coroutines.flow.StateFlow

private const val MAX_LIBRARY_PICK_ITEMS = 10
private const val SHELL_CAMERA_OWNER_KEY = "shell-camera"
private val PhotoAlertTouchTarget = 48.dp

@Immutable
internal data class PhotoCaptureHostCallbacks(
    val onConsumeRequest: (Long) -> Unit,
    /** The photo's hike, place, bytes, time it was accepted, and whether the clock was changed meanwhile. */
    val onCameraPhotoCaptured: (HikeId, String?, ByteArray, Long, Boolean) -> Unit,
    val onCameraCaptureFailed: (PhotoCaptureAlert) -> Unit,
    val onLibraryPhotosPicked: (HikeId, String?, List<String>) -> Unit,
    val onDismissAlert: () -> Unit,
    val onCameraCaptureBusyChanged: (Boolean) -> Unit = {},
    val tempStore: CameraCaptureTempStore? = null,
    val clockMillisProvider: () -> Long = { System.currentTimeMillis() },
    val clockOffsetMillisProvider: () -> Long = { System.currentTimeMillis() - SystemClock.elapsedRealtime() }
)

@Composable
internal fun PhotoCaptureRequests(
    pending: StateFlow<PhotoCaptureRequest?>,
    alerts: StateFlow<PhotoCaptureAlert?>,
    callbacks: PhotoCaptureHostCallbacks
) {
    val request by pending.collectAsStateWithLifecycle()
    val alert by alerts.collectAsStateWithLifecycle()
    PhotoCaptureHost(request, alert, callbacks)
}

/**
 * Shell-level host executing Android's system camera (`TakePicture`) and Photo Picker
 * (`PickMultipleVisualMedia`) contracts whenever any photo-capable route or floating control
 * enqueues a [PhotoCaptureRequest], persisting the pending target across configuration changes
 * and process recreation, and displaying Material 3 alerts on capture/import failure.
 */
@Suppress("LongParameterList")
@Composable
internal fun PhotoCaptureHost(
    pendingRequest: PhotoCaptureRequest?,
    alert: PhotoCaptureAlert?,
    callbacks: PhotoCaptureHostCallbacks,
    tempStore: CameraCaptureTempStore? = callbacks.tempStore,
    fileReader: (suspend (File) -> ByteArray?)? = null,
    clockMillisProvider: () -> Long = callbacks.clockMillisProvider
) {
    val launchCamera = rememberShellCameraLauncher(
        callbacks = callbacks,
        tempStore = tempStore,
        fileReader = fileReader,
        clockMillisProvider = clockMillisProvider
    )
    val launchLibrary = rememberShellLibraryLauncher(callbacks.onLibraryPhotosPicked, callbacks.onCameraCaptureFailed)

    LaunchedEffect(pendingRequest?.token) {
        val request = pendingRequest ?: return@LaunchedEffect
        callbacks.onConsumeRequest(request.token)
        when (request.kind) {
            PhotoCaptureRequestKind.CAMERA -> launchCamera(request)
            PhotoCaptureRequestKind.LIBRARY -> launchLibrary(request)
        }
    }

    if (alert != null) {
        PhotoCaptureAlertDialog(alert = alert, onDismiss = callbacks.onDismissAlert)
    }
}

@Composable
private fun rememberShellCameraLauncher(
    callbacks: PhotoCaptureHostCallbacks,
    tempStore: CameraCaptureTempStore?,
    fileReader: (suspend (File) -> ByteArray?)?,
    clockMillisProvider: () -> Long
): (PhotoCaptureRequest) -> Unit {
    val launchCapture = rememberCameraCaptureLauncher(
        ownerKey = SHELL_CAMERA_OWNER_KEY,
        filePrefix = CameraCaptureTempStore.DEFAULT_FILE_PREFIX,
        busyWhileCameraOpen = false,
        onBusyChanged = callbacks.onCameraCaptureBusyChanged,
        onCaptured = { accepted, bytes ->
            callbacks.onCameraPhotoCaptured(
                HikeId(accepted.hikeId),
                accepted.placeId,
                bytes,
                accepted.capturedAtEpochMillis,
                accepted.clockChanged
            )
        },
        onFailed = { callbacks.onCameraCaptureFailed(PhotoCaptureAlert.CAMERA_SAVE_FAILED) },
        tempStore = tempStore,
        fileReader = fileReader,
        clockMillisProvider = clockMillisProvider,
        clockOffsetMillisProvider = callbacks.clockOffsetMillisProvider
    )
    return { request ->
        launchCapture(
            CameraCaptureTarget(
                hikeId = request.subject.hikeId.value,
                placeId = request.subject.placeId
            )
        )
    }
}

@Composable
private fun rememberShellLibraryLauncher(
    onLibraryPhotosPicked: (HikeId, String?, List<String>) -> Unit,
    onCameraCaptureFailed: (PhotoCaptureAlert) -> Unit
): (PhotoCaptureRequest) -> Unit {
    var pendingHikeId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingPlaceId by rememberSaveable { mutableStateOf<String?>(null) }
    val libraryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(MAX_LIBRARY_PICK_ITEMS)
    ) { uris ->
        val hikeId = pendingHikeId?.let(::HikeId)
        val placeId = pendingPlaceId
        pendingHikeId = null
        pendingPlaceId = null
        if (hikeId != null && uris.isNotEmpty()) {
            onLibraryPhotosPicked(hikeId, placeId, uris.map { it.toString() })
        }
    }

    return { request ->
        pendingHikeId = request.subject.hikeId.value
        pendingPlaceId = request.subject.placeId
        libraryLauncher.launchPicker(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) {
            pendingHikeId = null
            pendingPlaceId = null
            onCameraCaptureFailed(PhotoCaptureAlert.LIBRARY_IMPORT_FAILED)
        }
    }
}

@Composable
private fun PhotoCaptureAlertDialog(alert: PhotoCaptureAlert, onDismiss: () -> Unit) {
    val (titleRes, messageRes) = when (alert) {
        PhotoCaptureAlert.CAMERA_SAVE_FAILED ->
            R.string.photo_alert_camera_failed_title to R.string.photo_alert_camera_failed_message
        PhotoCaptureAlert.LIBRARY_IMPORT_FAILED ->
            R.string.photo_alert_library_failed_title to R.string.photo_alert_library_failed_message
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(titleRes)) },
        text = { Text(text = stringResource(messageRes)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = PhotoAlertTouchTarget)
            ) {
                Text(text = stringResource(R.string.photo_alert_dismiss))
            }
        }
    )
}
