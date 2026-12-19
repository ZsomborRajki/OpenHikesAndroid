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
import app.openhikes.core.data.ProEntitlementRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.map.TrailMapPictureRenderer
import app.openhikes.core.map.TrailMapPictureRequest
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareElevationShape
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareGround
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareMapCredit
import app.openhikes.core.model.WalkShareMapLook
import app.openhikes.core.model.WalkShareMapTrack
import app.openhikes.core.model.WalkShareMapView
import app.openhikes.core.model.WalkShareOfferedPhotos
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareWidget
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Navigation-entry-scoped ViewModel driving the full-window walk share card editor, so the card's
 * picture, framing, shape, selection, and remembered layout survive rotations intact.
 *
 * The card opens straight on a picture: the walk's first photograph, or the trail on the card's own
 * shape for a hike with none, so there is always a card to look at, and a different picture is one
 * tap on the strip beside it. The card keeps the picture it has until a newly chosen one lands.
 *
 * The trail's map is a real OpenHikes map under the line when one can be had, and the line on the
 * hike's own color otherwise, with no error: a hiker with no signal still gets a card (see [showMap]
 * for a map that is slow to come). A map once drawn is kept for its shape while the editor is open,
 * so going back to it from a photograph, or changing anything but the shape, draws no map again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = WalkShareViewModel.Factory::class)
@Suppress("LongParameterList") // Hilt-injected: each seam is one the card needs, Pro's gate included.
class WalkShareViewModel @AssistedInject constructor(
    @Assisted(ASSISTED_HIKE_ID) rawHikeId: String,
    @Assisted(ASSISTED_WALK_ID) val walkId: String,
    private val hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    proEntitlementRepository: ProEntitlementRepository,
    mapProviderKeys: MapProviderKeys,
    private val cardExporter: WalkShareCardExporter,
    private val photoReader: WalkSharePhotoReader,
    private val mapPictureRenderer: TrailMapPictureRenderer,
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
    private var pictureBitmap: Bitmap? = null
    private var loadGeneration: Long = 0L
    private var loadJob: Job? = null
    private var exportGeneration: Long = 0L
    private var exportJob: Job? = null
    private var announcementToken: Long = 0L

    /**
     * Maps drawn while the editor is open, by the ground they show and how: at most one per shape.
     * Not recycled when dropped, since one may still be drawn on off the main thread; the collector
     * takes it once nothing holds it.
     */
    private val drawnMaps = object : LinkedHashMap<DrawnMapKey, Bitmap>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DrawnMapKey, Bitmap>?): Boolean =
            size > WalkShareFormat.entries.size
    }

    // The card's map follows the map the hiker sees, through the one gate: a Pro style they no
    // longer hold (OpenHikes Dark, say) is drawn as the free map until Pro returns.
    private val settingsFlow = combine(
        userSettingsRepository.userSettings.catch { exception ->
            if (exception is IOException) emit(UserSettings()) else throw exception
        },
        proEntitlementRepository.entitlement
    ) { settings, entitlement ->
        settings.copy(mapStyleId = MapStyleCatalog.renderable(settings.mapStyleId, mapProviderKeys, entitlement).id)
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
        val drawings = if (walk != null && prepared != null) {
            withContext(defaultDispatcher) {
                TrailDrawings(
                    shape = WalkShareRouteShape.fromProfile(prepared.profile, walk, trailMatchesWalk = trailMatches),
                    elevation = WalkShareElevationShape.fromProfile(
                        prepared.profile,
                        walk,
                        trailMatchesWalk = trailMatches
                    ),
                    track = WalkShareMapTrack.fromProfile(prepared.profile, walk, trailMatchesWalk = trailMatches)
                )
            }
        } else {
            TrailDrawings()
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
            drawings = drawings,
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
            picture = session.picture,
            pictureSize = session.pictureSize,
            pictureSource = session.pictureSource,
            loadingSource = session.loadingSource,
            mapFormat = session.mapFormat,
            mapCredit = session.mapCredit,
            figures = domain.figures,
            shape = domain.drawings.shape,
            elevation = domain.drawings.elevation,
            mapTrack = domain.drawings.track,
            mapLook = WalkShareMapLook.forMapStyle(domain.settings.mapStyleId),
            ground = session.ground,
            layout = session.layoutOverride ?: domain.settings.walkShareLayout,
            photoFrame = session.photoFrame,
            selectedWidget = session.selectedWidget,
            canvasSize = session.canvasSize,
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

    init {
        viewModelScope.launch { openOnFirstPicture() }
    }

    override fun onCleared() {
        loadGeneration += 1L
        loadJob?.cancel()
        loadJob = null
        exportGeneration += 1L
        exportJob?.cancel()
        exportJob = null
        bitmapGuard.retire(pictureBitmap)
        pictureBitmap = null
        drawnMaps.clear()
    }

    suspend fun loadThumbnailBytes(photo: HikePhoto): ByteArray? = hikeRepository.readPhotoThumbnailBytes(photo)

    fun onAction(action: WalkShareAction) {
        when (action) {
            WalkShareAction.ShowMap -> showMap(MapSubject.of(uiState.value), currentLayout.format)
            is WalkShareAction.SelectHikePhoto -> showHikePhoto(action.photo, reportsFailure = true)
            is WalkShareAction.SelectLibraryPhoto -> showPicture(WalkSharePictureSource.Library) {
                photoReader.readBitmap(action.uriString, HikePhotoStore.DISPLAY_MAX_EDGE_PX)?.let(::LoadedPicture)
            }
            is WalkShareAction.SelectLibraryBytes -> showPicture(WalkSharePictureSource.Library) {
                decode(action.bytes)?.let(::LoadedPicture)
            }
            WalkShareAction.PhotoPickFailed -> sessionState.update { it.copy(photoLoadFailed = true) }
            WalkShareAction.DismissPhotoLoadError -> sessionState.update { it.copy(photoLoadFailed = false) }
            WalkShareAction.ShareCard -> exportCard()
            WalkShareAction.ConsumeSharePhoto -> sessionState.update { it.copy(pendingSharePhoto = null) }
            WalkShareAction.DismissExportError -> sessionState.update { it.copy(exportFailed = false) }
            is WalkShareAction.ConsumeAnnouncement -> consumeAnnouncement(action.token)
            else -> applyEditorMutation(action)
        }
    }

    /**
     * Puts a new card on its first picture: the walk's first photograph where it can be opened, and
     * the trail's map where there is none or it cannot. Once, in the ViewModel's own scope, so a
     * rotation part way through neither cancels it nor starts it again. A picture the hiker chose
     * meanwhile is the card's picture.
     */
    private suspend fun openOnFirstPicture() {
        val domain = domainFlow.first { it.isRouteReady }
        val first = domain.offeredPhotos.firstOrNull()
        if (first != null && isStillOpening) {
            showHikePhoto(first, reportsFailure = false).join()
        }
        if (isStillOpening) {
            val subject = MapSubject(
                shape = domain.drawings.shape,
                track = domain.drawings.track,
                tintHex = domain.hike?.tintHex ?: RouteTint.DEFAULT_HEX,
                look = WalkShareMapLook.forMapStyle(domain.settings.mapStyleId)
            )
            val format = sessionState.value.layoutOverride?.format ?: domain.settings.walkShareLayout.format
            showMap(subject, format)
        }
    }

    private val isStillOpening: Boolean
        get() = sessionState.value.let { it.pictureSource == null && it.loadingSource == null }

    /** The layout as last changed here, which the shared UI state may not have caught up with yet. */
    private val currentLayout: WalkShareLayout
        get() = sessionState.value.layoutOverride ?: uiState.value.layout

    private fun applyEditorMutation(action: WalkShareAction) {
        val before = currentLayout
        val mutation = WalkShareEditorReducer.reduce(
            session = sessionState.value,
            currentLayout = before,
            action = action,
            nextToken = { ++announcementToken }
        )
        sessionState.value = mutation.session
        mutation.persistedLayout?.let { updated ->
            viewModelScope.launch {
                runCatching { userSettingsRepository.setWalkShareLayout(updated) }
            }
            if (updated.format != before.format) redrawMapIfShown(updated.format)
        }
    }

    private fun consumeAnnouncement(token: Long) {
        sessionState.update { current ->
            if (current.announcementEvent?.token == token) current.copy(announcementEvent = null) else current
        }
    }

    private fun showHikePhoto(photo: HikePhoto, reportsFailure: Boolean): Job =
        showPicture(WalkSharePictureSource.Photo(photo.id), reportsFailure = reportsFailure) {
            decode(hikeRepository.readPhotoBytes(photo))?.let(::LoadedPicture)
        }

    /**
     * Puts the card on the trail's map, drawn to the card's [format]: a real map under the line
     * when one can be had, and the line on the hike's own color when not.
     *
     * A map not there within [MAP_TIME_LIMIT_MILLIS] (a first drawing on a slow connection) puts
     * the line on the card meanwhile, with the strip still turning, and replaces it if the map
     * comes within [MAP_LATE_LIMIT_MILLIS]. A card shared meanwhile goes out as the one shown.
     * Choosing *Map* again tries once more.
     */
    private fun showMap(subject: MapSubject, format: WalkShareFormat) {
        val tintArgb = tintArgb(subject.tintHex)
        val poster = suspend {
            LoadedPicture(
                withContext(defaultDispatcher) { WalkShareMapPosterRenderer.render(subject.shape, tintArgb, format) }
            )
        }
        showPicture(WalkSharePictureSource.Map, mapFormat = format) { showMeanwhile ->
            val view = WalkShareMapView.around(subject.track, format)
            var isLineShown = false
            val map = view?.let {
                awaitMap(it, subject.look, format) {
                    showMeanwhile(poster())
                    isLineShown = true
                }
            }
            when {
                view != null && map != null -> {
                    val picture = withContext(defaultDispatcher) {
                        WalkShareMapPictureComposer.compose(map, view, subject.track, tintArgb)
                    }
                    LoadedPicture(picture, mapCredit = WalkShareMapCredit.text(mapPictureRenderer.attribution))
                }
                // The line is on the card already, and stays.
                isLineShown -> null
                else -> poster()
            }
        }
    }

    /**
     * The map [view] shows in [look], drawn once while the editor is open, calling [meanwhile] once
     * it has not come within [MAP_TIME_LIMIT_MILLIS]: `null` when none could be had within
     * [MAP_LATE_LIMIT_MILLIS], which is tried again the next time the map is shown.
     */
    private suspend fun awaitMap(
        view: WalkShareMapView,
        look: WalkShareMapLook,
        format: WalkShareFormat,
        meanwhile: suspend () -> Unit
    ): Bitmap? {
        val key = DrawnMapKey(view, look)
        drawnMaps[key]?.let { return it }
        val request = TrailMapPictureRequest(
            view = view,
            look = look,
            pixelWidth = WalkShareFormat.PIXEL_WIDTH,
            pixelHeight = format.pixelHeight
        )
        return coroutineScope {
            val drawing = async {
                withTimeoutOrNull(MAP_LATE_LIMIT_MILLIS) { mapPictureRenderer.render(request) }
                    ?.also { drawnMaps[key] = it }
            }
            withTimeoutOrNull(MAP_TIME_LIMIT_MILLIS) { drawing.await() } ?: run {
                if (!drawing.isCompleted) meanwhile()
                drawing.await()
            }
        }
    }

    /**
     * A map is drawn to the card's shape, so a card on one, or waiting for one, draws it again when
     * the shape changes. Any other picture only shows a different part of itself.
     */
    private fun redrawMapIfShown(format: WalkShareFormat) {
        val session = sessionState.value
        val needsMap = if (session.loadingSource == WalkSharePictureSource.Map) {
            session.pendingMapFormat != format
        } else {
            session.loadingSource == null && session.mapFormat != null && session.mapFormat != format
        }
        if (needsMap) showMap(MapSubject.of(uiState.value), format)
    }

    /**
     * Puts the card on the picture [load] gives, once it has. A choice made while another is still
     * loading replaces it: the earlier picture is dropped when it lands.
     *
     * @param reportsFailure false for the picture a card opens on, which the hiker did not ask for.
     */
    private fun showPicture(
        source: WalkSharePictureSource,
        mapFormat: WalkShareFormat? = null,
        reportsFailure: Boolean = true,
        load: suspend (showMeanwhile: suspend (LoadedPicture) -> Unit) -> LoadedPicture?
    ): Job {
        val generation = ++loadGeneration
        loadJob?.cancel()
        sessionState.update {
            it.copy(loadingSource = source, pendingMapFormat = mapFormat, photoLoadFailed = false)
        }
        val job = viewModelScope.launch {
            var hasShownMeanwhile = false
            val loaded = load { meanwhile ->
                val ground = readGround(meanwhile.bitmap)
                if (generation != loadGeneration) {
                    meanwhile.bitmap.recycle()
                } else {
                    // On the card, and still on its way: the strip keeps turning.
                    install(meanwhile.bitmap, ground, source, mapFormat, meanwhile.mapCredit)
                    sessionState.update { it.copy(loadingSource = source, pendingMapFormat = mapFormat) }
                    hasShownMeanwhile = true
                }
            }
            val bitmap = loaded?.bitmap
            val ground = bitmap?.let { readGround(it) }
            if (generation != loadGeneration) {
                bitmap?.recycle()
                return@launch
            }
            if (loaded == null || bitmap == null) {
                sessionState.update {
                    it.copy(
                        loadingSource = null,
                        pendingMapFormat = null,
                        photoLoadFailed = reportsFailure && !hasShownMeanwhile
                    )
                }
                // The card keeps the picture it had, which can be a map of a shape changed meanwhile.
                if (mapFormat == null) redrawMapIfShown(currentLayout.format)
                return@launch
            }
            install(bitmap, ground, source, mapFormat, loaded.mapCredit)
        }
        loadJob = job
        return job
    }

    /** How bright [bitmap] is, read off the main thread; a picture dropped meanwhile is recycled. */
    private suspend fun readGround(bitmap: Bitmap): WalkShareGround? = try {
        withContext(defaultDispatcher) { WalkShareGroundReader.read(bitmap) }
    } catch (cancelled: CancellationException) {
        bitmap.recycle()
        throw cancelled
    }

    private suspend fun decode(bytes: ByteArray?): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        return withContext(defaultDispatcher) {
            PhotoBitmapDecoder.decodeUprightBitmap(bytes, HikePhotoStore.DISPLAY_MAX_EDGE_PX)
        }
    }

    private fun install(
        bitmap: Bitmap,
        ground: WalkShareGround?,
        source: WalkSharePictureSource,
        mapFormat: WalkShareFormat?,
        mapCredit: String?
    ) {
        // A share already tapped goes out as the card the hiker saw: its export holds that
        // picture until it is done, so the new one only changes the card from here on.
        val previous = pictureBitmap
        pictureBitmap = bitmap
        val size = WalkShareSize(width = bitmap.width.toDouble(), height = bitmap.height.toDouble())
        sessionState.update { current ->
            current.copy(
                picture = bitmap.asImageBitmap(),
                pictureSize = size,
                pictureSource = source,
                ground = ground,
                loadingSource = null,
                mapFormat = mapFormat,
                mapCredit = mapCredit,
                pendingMapFormat = null,
                photoFrame = WalkSharePhotoFrame(),
                // A map draws the trail, so the route box and its options go.
                selectedWidget = current.selectedWidget.takeUnless {
                    mapFormat != null && it == WalkShareWidget.ROUTE
                },
                photoLoadFailed = false
            )
        }
        bitmapGuard.retire(previous?.takeIf { it !== bitmap })
    }

    private fun exportCard() {
        val snapshot = uiState.value
        val bitmap = pictureBitmap
        val figures = snapshot.figures
        if (bitmap == null || figures == null || !snapshot.canShare) return

        val request = WalkShareExportRequest(
            photo = bitmap,
            figures = figures,
            shape = snapshot.shape,
            tintColorArgb = tintArgb(snapshot.tintHex),
            layout = snapshot.layout,
            photoFrame = snapshot.photoFrame,
            distanceUnit = snapshot.distanceUnit,
            showsRoute = snapshot.isRouteShown,
            elevation = snapshot.elevation,
            ground = snapshot.ground,
            // Set with the picture itself, which the shared UI state may not have caught up with.
            mapCredit = sessionState.value.mapCredit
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
        val drawings: TrailDrawings,
        val settings: UserSettings
    )

    /** The trail as the card draws it: the line, its heights, and its coordinates for a real map. */
    private data class TrailDrawings(
        val shape: WalkShareRouteShape = WalkShareRouteShape.Empty,
        val elevation: WalkShareElevationShape = WalkShareElevationShape.Empty,
        val track: WalkShareMapTrack = WalkShareMapTrack.Empty
    )

    /** What the trail's map is drawn of. */
    private data class MapSubject(
        val shape: WalkShareRouteShape,
        val track: WalkShareMapTrack,
        val tintHex: String,
        val look: WalkShareMapLook
    ) {
        companion object {
            fun of(state: WalkShareUiState) = MapSubject(
                shape = state.shape,
                track = state.mapTrack,
                tintHex = state.tintHex,
                look = state.mapLook
            )
        }
    }

    private data class DrawnMapKey(val view: WalkShareMapView, val look: WalkShareMapLook)

    /** A picture opened for the card, and the credit it carries when it is a real map. */
    private class LoadedPicture(val bitmap: Bitmap, val mapCredit: String? = null)

    companion object {
        const val ASSISTED_HIKE_ID = "hikeId"
        const val ASSISTED_WALK_ID = "walkId"
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        /** How long the card waits for a real map before it shows the line on its own meanwhile. */
        const val MAP_TIME_LIMIT_MILLIS = 10_000L

        /** How long a real map is waited for at all; the line alone stays on the card after it. */
        const val MAP_LATE_LIMIT_MILLIS = 30_000L
        private const val FALLBACK_HIKE_TITLE = "Hike"
    }
}

private const val DEFAULT_TINT_ARGB = 0xFF2E7D32.toInt()

private fun tintArgb(tintHex: String): Int =
    parseHexColorOrDefault(tintHex, Color(DEFAULT_TINT_ARGB)).toOpaque().toArgb()
