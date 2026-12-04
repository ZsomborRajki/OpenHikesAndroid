package app.openhikes.feature.walks

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.data.HikePhotoStore
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareOfferedPhotos
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.ui.components.PhotoBitmapDecoder
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Navigation-entry-scoped ViewModel driving the full-window Walk Share flow so photo choice,
 * framing, selection, and remembered layout survive portrait/landscape rotations intact.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = WalkShareViewModel.Factory::class)
class WalkShareViewModel @AssistedInject constructor(
    @Assisted(ASSISTED_HIKE_ID) rawHikeId: String,
    @Assisted(ASSISTED_WALK_ID) val walkId: String,
    private val hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val cardExporter: WalkShareCardExporter,
    private val photoReader: WalkSharePhotoReader,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(
            @Assisted(ASSISTED_HIKE_ID) rawHikeId: String,
            @Assisted(ASSISTED_WALK_ID) walkId: String
        ): WalkShareViewModel
    }

    val hikeId: HikeId = HikeId(rawHikeId)

    private val sessionState = MutableStateFlow(WalkShareSessionData())
    private val bitmapGuard = BitmapLifetimeGuard()
    private var editorBitmap: Bitmap? = null
    private var loadGeneration: Long = 0L
    private var loadJob: Job? = null
    private var exportGeneration: Long = 0L
    private var exportJob: Job? = null
    private var announcementToken: Long = 0L

    private val settingsFlow = userSettingsRepository.userSettings.catch { exception ->
        if (exception is IOException) emit(UserSettings()) else throw exception
    }

    private val routePreparedFlow = hikeRepository.observeHike(hikeId)
        .map { it?.route }
        .distinctUntilChanged()
        .mapLatest { route ->
            if (route.isNullOrEmpty()) {
                null
            } else {
                PreparedShareRoute(
                    profile = RouteProfile.from(route),
                    revision = TrailWalkRecord.routeRevision(route)
                )
            }
        }
        .flowOn(defaultDispatcher)

    private val domainFlow = combine(
        hikeRepository.observeHike(hikeId),
        hikeRepository.observeWalk(walkId),
        routePreparedFlow,
        settingsFlow
    ) { hike: Hike?, walk: HikeWalk?, prepared: PreparedShareRoute?, settings: UserSettings ->
        val trailMatches = walk != null && prepared != null && walk.isAlong(prepared.revision)
        val shape = if (walk != null && prepared != null) {
            withContext(defaultDispatcher) {
                WalkShareRouteShape.fromProfile(prepared.profile, walk, trailMatchesWalk = trailMatches)
            }
        } else {
            WalkShareRouteShape.Empty
        }
        val title = hike?.displayTitle?.takeIf { it.isNotBlank() } ?: FALLBACK_HIKE_TITLE
        val figures = walk?.let {
            WalkShareFigures.from(
                walk = it,
                title = title,
                profile = if (trailMatches) prepared.profile else null
            )
        }
        val offered = if (hike != null && walk != null) {
            WalkShareOfferedPhotos.select(
                photos = hike.orderedPhotos,
                walkStartedAtMillis = walk.startedAtEpochMillis,
                walkEndedAtMillis = walk.endedAtEpochMillis
            )
        } else {
            emptyList()
        }
        DomainSnapshot(
            hike = hike,
            walk = walk,
            isRouteReady = walk != null && prepared != null,
            offeredPhotos = offered,
            figures = figures,
            shape = shape,
            settings = settings
        )
    }

    val uiState: StateFlow<WalkShareUiState> = combine(domainFlow, sessionState) { domain, session ->
        WalkShareUiState(
            hikeId = hikeId,
            walkId = walkId,
            hikeTitle = domain.hike?.displayTitle.orEmpty(),
            tintHex = domain.hike?.tintHex ?: RouteTint.DEFAULT_HEX,
            distanceUnit = domain.settings.distanceUnit,
            isRouteReady = domain.isRouteReady,
            isMissingWalk = domain.walk == null,
            offeredPhotos = domain.offeredPhotos,
            stage = session.stage,
            editorPhoto = session.editorPhoto,
            editorPhotoSize = session.editorPhotoSize,
            figures = domain.figures,
            shape = domain.shape,
            layout = session.layoutOverride ?: domain.settings.walkShareLayout,
            photoFrame = session.photoFrame,
            selectedWidget = session.selectedWidget,
            canvasSize = session.canvasSize,
            isLoadingPhoto = session.isLoadingPhoto,
            photoLoadFailed = session.photoLoadFailed,
            isExporting = session.isExporting,
            exportFailed = session.exportFailed,
            pendingSharePhoto = session.pendingSharePhoto,
            announcementEvent = session.announcementEvent
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = WalkShareUiState(hikeId = hikeId, walkId = walkId)
    )

    override fun onCleared() {
        loadGeneration += 1L
        loadJob?.cancel()
        loadJob = null
        exportGeneration += 1L
        exportJob?.cancel()
        exportJob = null
        bitmapGuard.retire(editorBitmap)
        editorBitmap = null
    }

    suspend fun loadThumbnailBytes(photo: HikePhoto): ByteArray? = hikeRepository.readPhotoThumbnailBytes(photo)

    fun onAction(action: WalkShareAction) {
        when (action) {
            is WalkShareAction.SelectHikePhoto -> loadHikePhoto(action.photo)
            is WalkShareAction.SelectLibraryPhoto -> loadLibraryPhoto(action.uriString)
            is WalkShareAction.SelectLibraryBytes -> decodeAndOpenEditor(action.bytes)
            WalkShareAction.PhotoPickFailed -> sessionState.update { it.copy(photoLoadFailed = true) }
            WalkShareAction.DismissPhotoLoadError -> sessionState.update { it.copy(photoLoadFailed = false) }
            WalkShareAction.BackToPicker -> returnToPicker()
            WalkShareAction.ShareCard -> exportCard()
            WalkShareAction.ConsumeSharePhoto -> sessionState.update { it.copy(pendingSharePhoto = null) }
            WalkShareAction.DismissExportError -> sessionState.update { it.copy(exportFailed = false) }
            is WalkShareAction.ConsumeAnnouncement -> consumeAnnouncement(action.token)
            else -> applyEditorMutation(action)
        }
    }

    private fun applyEditorMutation(action: WalkShareAction) {
        val currentLayout = sessionState.value.layoutOverride ?: uiState.value.layout
        val mutation = WalkShareEditorReducer.reduce(
            session = sessionState.value,
            currentLayout = currentLayout,
            action = action,
            nextToken = { ++announcementToken }
        )
        sessionState.value = mutation.session
        mutation.persistedLayout?.let { updated ->
            viewModelScope.launch {
                runCatching { userSettingsRepository.setWalkShareLayout(updated) }
            }
        }
    }

    private fun consumeAnnouncement(token: Long) {
        sessionState.update { current ->
            if (current.announcementEvent?.token == token) current.copy(announcementEvent = null) else current
        }
    }

    private fun loadHikePhoto(photo: HikePhoto) {
        startPhotoLoad { hikeRepository.readPhotoBytes(photo) }
    }

    private fun loadLibraryPhoto(uriString: String) {
        startPhotoLoad { photoReader.readBytes(uriString) }
    }

    private fun decodeAndOpenEditor(bytes: ByteArray) {
        startPhotoLoad { bytes }
    }

    private fun startPhotoLoad(readBytes: suspend () -> ByteArray?) {
        val generation = ++loadGeneration
        loadJob?.cancel()
        sessionState.update { it.copy(isLoadingPhoto = true, photoLoadFailed = false) }
        loadJob = viewModelScope.launch {
            val bytes = readBytes()
            if (generation != loadGeneration) return@launch
            if (bytes == null || bytes.isEmpty()) {
                sessionState.update { it.copy(isLoadingPhoto = false, photoLoadFailed = true) }
                return@launch
            }
            decodeForGeneration(bytes, generation)
        }
    }

    private suspend fun decodeForGeneration(bytes: ByteArray, generation: Long) {
        val decoded = withContext(defaultDispatcher) {
            PhotoBitmapDecoder.decodeUprightBitmap(bytes, HikePhotoStore.DISPLAY_MAX_EDGE_PX)
        }
        if (generation != loadGeneration) {
            decoded?.recycle()
            return
        }
        if (decoded == null) {
            sessionState.update { it.copy(isLoadingPhoto = false, photoLoadFailed = true) }
            return
        }
        exportGeneration += 1L
        exportJob?.cancel()
        exportJob = null
        val previous = editorBitmap
        editorBitmap = decoded
        val photoSize = WalkShareSize(width = decoded.width.toDouble(), height = decoded.height.toDouble())
        val imageBitmap = decoded.asImageBitmap()
        sessionState.update { current ->
            current.copy(
                stage = WalkShareStage.EDITOR,
                editorPhoto = imageBitmap,
                editorPhotoSize = photoSize,
                photoFrame = WalkSharePhotoFrame(),
                selectedWidget = null,
                isLoadingPhoto = false,
                photoLoadFailed = false,
                isExporting = false,
                exportFailed = false,
                pendingSharePhoto = null
            )
        }
        bitmapGuard.retire(previous?.takeIf { it !== decoded })
    }

    private fun returnToPicker() {
        loadGeneration += 1L
        loadJob?.cancel()
        loadJob = null
        exportGeneration += 1L
        exportJob?.cancel()
        exportJob = null
        val previous = editorBitmap
        editorBitmap = null
        sessionState.update { current ->
            current.copy(
                stage = WalkShareStage.PICKER,
                editorPhoto = null,
                editorPhotoSize = WalkShareSize.Zero,
                photoFrame = WalkSharePhotoFrame(),
                selectedWidget = null,
                isLoadingPhoto = false,
                isExporting = false,
                exportFailed = false,
                pendingSharePhoto = null
            )
        }
        bitmapGuard.retire(previous)
    }

    private fun exportCard() {
        val snapshot = uiState.value
        val bitmap = editorBitmap
        val figures = snapshot.figures
        if (bitmap == null || figures == null || !snapshot.canShare) return

        val tintColorArgb = parseHexColorOrDefault(snapshot.tintHex, Color(DEFAULT_TINT_ARGB)).toOpaque().toArgb()
        val request = WalkShareExportRequest(
            photo = bitmap,
            figures = figures,
            shape = snapshot.shape,
            tintColorArgb = tintColorArgb,
            layout = snapshot.layout,
            photoFrame = snapshot.photoFrame,
            canvasSize = snapshot.canvasSize,
            distanceUnit = snapshot.distanceUnit
        )
        val generation = ++exportGeneration
        exportJob?.cancel()
        bitmapGuard.retainForExport(bitmap)
        sessionState.update { it.copy(isExporting = true, exportFailed = false) }
        val job = viewModelScope.launch {
            val result = cardExporter.export(request)
            if (generation != exportGeneration) return@launch
            sessionState.update { current ->
                result.fold(
                    onSuccess = { prepared -> current.copy(isExporting = false, pendingSharePhoto = prepared) },
                    onFailure = { current.copy(isExporting = false, exportFailed = true) }
                )
            }
        }
        job.invokeOnCompletion { bitmapGuard.releaseFromExport(bitmap) }
        exportJob = job
    }

    private class BitmapLifetimeGuard {
        private val inFlightCounts = IdentityHashMap<Bitmap, Int>()
        private val retired = Collections.newSetFromMap(IdentityHashMap<Bitmap, Boolean>())

        @Synchronized
        fun retainForExport(bitmap: Bitmap) {
            inFlightCounts[bitmap] = (inFlightCounts[bitmap] ?: 0) + 1
        }

        @Synchronized
        fun releaseFromExport(bitmap: Bitmap) {
            val remaining = (inFlightCounts[bitmap] ?: 0) - 1
            if (remaining > 0) {
                inFlightCounts[bitmap] = remaining
            } else {
                inFlightCounts.remove(bitmap)
                if (retired.remove(bitmap) && !bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }

        @Synchronized
        fun retire(bitmap: Bitmap?) {
            if (bitmap == null || bitmap.isRecycled) return
            if ((inFlightCounts[bitmap] ?: 0) > 0) {
                retired.add(bitmap)
            } else {
                bitmap.recycle()
            }
        }
    }

    private data class PreparedShareRoute(val profile: RouteProfile, val revision: String)

    private data class DomainSnapshot(
        val hike: Hike?,
        val walk: HikeWalk?,
        val isRouteReady: Boolean,
        val offeredPhotos: List<HikePhoto>,
        val figures: WalkShareFigures?,
        val shape: WalkShareRouteShape,
        val settings: UserSettings
    )

    companion object {
        const val ASSISTED_HIKE_ID = "hikeId"
        const val ASSISTED_WALK_ID = "walkId"
        private const val STOP_TIMEOUT_MILLIS = 5_000L
        private const val FALLBACK_HIKE_TITLE = "Hike"
        private const val DEFAULT_TINT_ARGB = 0xFF2E7D32.toInt()
    }
}
