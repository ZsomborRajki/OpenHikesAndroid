package app.openhikes.shell

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.PhotoMetadataCodec
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.map.PhotoCaptureAlert
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Saves the photos the camera took and imports the ones picked from the library, each with the
 * place it was taken at where that is known, and says so when it fails.
 *
 * Made by the view model, so a photo still being read or saved outlives a turned phone.
 */
internal class MapPhotoCapture(
    private val controller: PhotoCaptureController,
    private val hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val recordingController: RecordingController,
    private val clock: OpenHikesClock,
    private val defaultDispatcher: CoroutineDispatcher,
    private val scope: CoroutineScope
) {
    private var cameraReadBusyToken: Long? = null

    fun hostCallbacks(): PhotoCaptureHostCallbacks = PhotoCaptureHostCallbacks(
        onConsumeRequest = controller::consumeRequest,
        onCameraPhotoCaptured = ::onCameraPhotoCaptured,
        onCameraCaptureFailed = controller::showAlert,
        onLibraryPhotosPicked = ::onLibraryPhotosPicked,
        onDismissAlert = controller::dismissAlert,
        onCameraCaptureBusyChanged = ::onCameraCaptureBusyChanged,
        tempStore = controller.tempStore,
        clockMillisProvider = clock::nowEpochMillis,
        clockOffsetMillisProvider = { clock.nowEpochMillis() - clock.monotonicMillis() }
    )

    fun onCameraCaptureBusyChanged(busy: Boolean) {
        if (busy) {
            if (cameraReadBusyToken == null) {
                cameraReadBusyToken = controller.acquireBusyToken()
            }
        } else {
            cameraReadBusyToken?.let { token ->
                cameraReadBusyToken = null
                controller.releaseBusyToken(token)
            }
        }
    }

    fun onCameraPhotoCaptured(
        hikeId: HikeId,
        placeId: String?,
        bytes: ByteArray,
        fallbackCapturedAtMillis: Long,
        clockChanged: Boolean = false
    ) {
        val busyToken = controller.acquireBusyToken()
        scope.launch {
            try {
                val saveToLibrary = try {
                    userSettingsRepository.userSettings.first().savePhotosToLibrary
                } catch (_: IOException) {
                    false
                }
                val exifCapturedAt = withContext(defaultDispatcher) {
                    PhotoMetadataCodec.readMetadata(bytes).capturedAtEpochMillis
                }
                val resolvedShutterMillis = exifCapturedAt ?: fallbackCapturedAtMillis
                // A recording places a photo by its shutter time. With the clock changed while the
                // camera was open, that time may be on either clock: no position beats a wrong one.
                val coordinate = if (clockChanged && placeId == null && isRecordingInto(hikeId)) {
                    null
                } else {
                    resolveCapturedPhotoCoordinate(hikeId, placeId, resolvedShutterMillis)
                }
                val result = hikeRepository.addCameraPhoto(
                    hikeId = hikeId,
                    rawBytes = bytes,
                    capturedAtEpochMillis = resolvedShutterMillis,
                    coordinate = coordinate,
                    placeId = placeId,
                    saveToSystemLibrary = saveToLibrary
                )
                if (result.isFailure) {
                    controller.showAlert(PhotoCaptureAlert.CAMERA_SAVE_FAILED)
                }
            } finally {
                controller.releaseBusyToken(busyToken)
            }
        }
    }

    fun onLibraryPhotosPicked(hikeId: HikeId, placeId: String?, uriStrings: List<String>) {
        if (uriStrings.isEmpty()) return
        val startEpoch = controller.importCancellationEpoch.value
        val busyToken = controller.acquireBusyToken()
        scope.launch {
            try {
                val results = hikeRepository.addPickedPhotoUris(
                    hikeId = hikeId,
                    uriStrings = uriStrings,
                    placeId = placeId,
                    fallbackCoordinate = {
                        resolveCapturedPhotoCoordinate(hikeId, placeId, shutterEpochMillis = null)
                    },
                    shouldContinue = {
                        controller.importCancellationEpoch.value == startEpoch
                    }
                )
                if (results.any { it.isFailure } &&
                    controller.importCancellationEpoch.value == startEpoch
                ) {
                    controller.showAlert(PhotoCaptureAlert.LIBRARY_IMPORT_FAILED)
                }
            } finally {
                controller.releaseBusyToken(busyToken)
            }
        }
    }

    private suspend fun resolveCapturedPhotoCoordinate(
        hikeId: HikeId,
        placeId: String?,
        shutterEpochMillis: Long?
    ): GeoCoordinate? {
        val registered = controller.subjectFor(hikeId, placeId)
        if (registered != null) {
            return registered.anchorProvider(shutterEpochMillis)
        }
        return when {
            placeId != null -> hikeRepository.observeHike(hikeId).first()
                ?.places
                ?.firstOrNull { it.id == placeId }
                ?.coordinate
            isRecordingInto(hikeId) -> recordingController.photoCoordinateAt(shutterEpochMillis)
            else -> null
        }
    }

    private fun isRecordingInto(hikeId: HikeId): Boolean =
        recordingController.state.value.let { it.isActive && it.sessionId == hikeId.value }
}
