package app.openhikes.feature.walks

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.data.HikePhotoStore
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.PhotoBitmapDecoder
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.map.TrailMapPictureRenderer
import app.openhikes.core.map.TrailMapPictureRequest
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeWalk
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
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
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
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.withIndex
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
 * so a new highlight or a return from a photograph can reuse the same ground under the line.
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
    private val mapPictureRenderer: TrailMapPictureRenderer,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    libraryStorage: LibraryStorage = LibraryStorage.Durable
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

    private var loadGeneration: Long = 0L
    private var loadJob: Job? = null
    private var exportGeneration: Long = 0L
    private var exportJob: Job? = null

    /**
     * Maps drawn while the editor is open, by the ground they show and how: at most one per shape.
     * Not recycled when dropped, since one may still be drawn on off the main thread; the collector
     * takes it once nothing holds it.
     */
    private val drawnMaps = object : LinkedHashMap<DrawnMapKey, Bitmap>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DrawnMapKey, Bitmap>?): Boolean =
            size > WalkShareFormat.entries.size
    }

    private val settingsFlow = userSettingsRepository.userSettings.catch { exception ->
        if (exception is IOException) emit(UserSettings()) else throw exception
    }

    /**
     * Drive can replace both rows in one commit, but either query can answer first. Each new walk
     * starts a fresh hike read. Conversely, check the walk again after reading the hike, so a hike
     * delivered first cannot be drawn with the previous walk. Keep the last profile for edits that
     * leave the line alone, and withdraw Share while either read or the new profile is pending.
     */
    private val libraryContent = channelFlow<DomainSnapshot> {
        var previous: DomainSnapshot? = null

        suspend fun invalidate() {
            previous?.takeIf { it.isRouteReady }?.let {
                val pending = it.copy(isRouteReady = false, figures = null)
                previous = pending
                send(pending)
            }
        }

        hikeRepository.observeWalk(walkId).distinctUntilChanged().collectLatest { walk ->
            invalidate()
            val retry = MutableStateFlow(0)
            val hikes = retry.flatMapLatest {
                hikeRepository.observeHike(hikeId).distinctUntilChanged()
            }.flowOn(defaultDispatcher)
            hikes.collectLatest read@{ hike ->
                invalidate()
                // A new walk normally cancels this read. If it reverts before the outer query
                // notices, the fresh query sees the return. Check the hike again in that case:
                // the one we have may belong to the intervening walk.
                val match = hikeRepository.observeWalk(walkId).withIndex().first { it.value == walk }
                if (match.index > 0) {
                    retry.value++
                    return@read
                }
                val snapshot = withContext(defaultDispatcher) {
                    val prepared = if (hike?.route == previous?.hike?.route) previous?.prepared else prepareRoute(hike)
                    snapshot(hike, walk, prepared)
                }
                previous = snapshot
                send(snapshot)
            }
        }
    }

    // A restored editor must not open a picture or report a deletion from the temporary library.
    private val domainFlow = flow<DomainSnapshot?> {
        if (libraryStorage.isDurable()) emitAll(libraryContent) else emit(null)
    }

    val uiState: StateFlow<WalkShareUiState> = combine(
        domainFlow,
        sessionState,
        settingsFlow
    ) { domain, session, settings ->
        if (domain == null) {
            return@combine WalkShareUiState(hikeId = hikeId, walkId = walkId, isLibraryUnavailable = true)
        }
        val layout = session.layoutOverride ?: settings.walkShareLayout
        val subject = domain.mapSubject(layout.format, settings)
        // Never put today's figures on an earlier line, even for the first frame of a redraw.
        val pictureMatches = session.map == null || (domain.isRouteReady && session.map == subject)
        WalkShareUiState(
            hikeId = hikeId,
            walkId = walkId,
            hikeTitle = domain.hike?.displayTitle.orEmpty(),
            tintHex = domain.hike?.tintHex ?: RouteTint.DEFAULT_HEX,
            distanceUnit = settings.distanceUnit,
            isRouteReady = domain.isRouteReady,
            isMissingWalk = domain.walk == null || domain.hike == null,
            offeredPhotos = domain.offeredPhotos,
            picture = session.picture.takeIf { pictureMatches },
            pictureSize = session.pictureSize,
            pictureSource = session.pictureSource,
            loadingSource = session.loadingSource,
            mapFormat = session.map?.format,
            mapCredit = session.mapCredit.takeIf { pictureMatches },
            figures = domain.figures,
            shape = domain.drawings.shape,
            elevation = domain.drawings.elevation,
            mapTrack = domain.drawings.track,
            mapLook = WalkShareMapLook.forMapStyle(settings.mapStyleId),
            ground = session.ground,
            layout = layout,
            photoFrame = session.photoFrame,
            selectedWidget = session.selectedWidget,
            canvasSize = session.canvasSize,
            photoLoadFailed = session.photoLoadFailed,
            isExporting = session.isExporting,
            exportFailed = session.exportFailed,
            pendingSharePhoto = session.pendingSharePhoto
        )
    }.onEach { state ->
        if (state.isRouteReady) redrawMapIfShown(state)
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
        drawnMaps.clear()
    }

    suspend fun loadThumbnailBytes(photo: HikePhoto): ByteArray? = hikeRepository.readPhotoThumbnailBytes(photo)

    /**
     * Takes the prepared card for the share sheet and clears it in the same step, so a route
     * recreated before [uiState] catches up finds nothing to open and never starts a second chooser.
     */
    fun claimSharePhoto(): PreparedSharePhoto? =
        sessionState.getAndUpdate { it.copy(pendingSharePhoto = null) }.pendingSharePhoto

    fun onAction(action: WalkShareAction) {
        when (action) {
            WalkShareAction.ShowMap -> {
                sessionState.update { it.copy(photoLoadFailed = false) }
                showMap(MapSubject.of(uiState.value, currentLayout.format))
            }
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
            WalkShareAction.ShareSheetFailed -> sessionState.update { it.copy(exportFailed = true) }
            WalkShareAction.DismissExportError -> sessionState.update { it.copy(exportFailed = false) }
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
        val state = uiState.first { it.isLibraryUnavailable || it.isRouteReady }
        if (state.isLibraryUnavailable) return
        val first = state.offeredPhotos.firstOrNull()
        if (first != null && isStillOpening) {
            showHikePhoto(first, reportsFailure = false).join()
        }
        if (isStillOpening) {
            val format = sessionState.value.layoutOverride?.format ?: state.layout.format
            showMap(MapSubject.of(state, format))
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
            action = action
        )
        sessionState.value = mutation.session
        mutation.persistedLayout?.let { updated ->
            viewModelScope.launch {
                runCatching { userSettingsRepository.setWalkShareLayout(updated) }
            }
        }
    }

    private fun showHikePhoto(photo: HikePhoto, reportsFailure: Boolean): Job =
        showPicture(WalkSharePictureSource.Photo(photo.id), reportsFailure = reportsFailure) {
            decode(hikeRepository.readPhotoBytes(photo))?.let(::LoadedPicture)
        }

    /**
     * Puts the card on the trail's map, drawn to the card's format: a real map under the line
     * when one can be had, and the line on the hike's own color when not.
     *
     * A map not there within [MAP_TIME_LIMIT_MILLIS] (a first drawing on a slow connection) puts
     * the line on the card meanwhile, with the strip still turning, and replaces it if the map
     * comes within [MAP_LATE_LIMIT_MILLIS]. A card shared meanwhile goes out as the one shown.
     * Choosing *Map* again tries once more.
     */
    private fun showMap(subject: MapSubject) {
        val format = subject.format
        val tintArgb = tintArgb(subject.tintHex)
        val poster = suspend {
            LoadedPicture(
                withContext(defaultDispatcher) { WalkShareMapPosterRenderer.render(subject.shape, tintArgb, format) }
            )
        }
        showPicture(WalkSharePictureSource.Map, map = subject) { showMeanwhile ->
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

    /** Follow changes to the chosen map, including a render in flight. A pending photo wins. */
    private fun redrawMapIfShown(state: WalkShareUiState) {
        val session = sessionState.value
        val selected = if (session.loadingSource == null) session.map else session.pendingMap
        if (selected == null) return
        val subject = MapSubject.of(state, session.layoutOverride?.format ?: state.layout.format)
        if (selected != subject) showMap(subject)
    }

    /**
     * Puts the card on the picture [load] gives, once it has. A choice made while another is still
     * loading replaces it: the earlier picture is dropped when it lands.
     *
     * @param reportsFailure false for the picture a card opens on, which the hiker did not ask for.
     */
    private fun showPicture(
        source: WalkSharePictureSource,
        map: MapSubject? = null,
        reportsFailure: Boolean = true,
        load: suspend (showMeanwhile: suspend (LoadedPicture) -> Unit) -> LoadedPicture?
    ): Job {
        val generation = ++loadGeneration
        loadJob?.cancel()
        sessionState.update {
            it.copy(loadingSource = source, pendingMap = map, photoLoadFailed = map != null && it.photoLoadFailed)
        }
        val job = viewModelScope.launch {
            var hasShownMeanwhile = false
            val loaded = load { meanwhile ->
                val ground = readGround(meanwhile.bitmap)
                if (generation != loadGeneration) {
                    meanwhile.bitmap.recycle()
                } else {
                    // On the card, and still on its way: the strip keeps turning.
                    install(meanwhile.bitmap, ground, source, map, meanwhile.mapCredit)
                    sessionState.update { it.copy(loadingSource = source, pendingMap = map) }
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
                        pendingMap = null,
                        photoLoadFailed = it.photoLoadFailed || (reportsFailure && !hasShownMeanwhile)
                    )
                }
                return@launch
            }
            install(bitmap, ground, source, map, loaded.mapCredit)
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
        map: MapSubject?,
        mapCredit: String?
    ) {
        // A share already tapped goes out as the card the hiker saw: its export holds that
        // picture until it is done, so the new one only changes the card from here on.
        val size = WalkShareSize(width = bitmap.width.toDouble(), height = bitmap.height.toDouble())
        sessionState.update { current ->
            current.copy(
                picture = bitmap.asImageBitmap(),
                pictureSize = size,
                pictureSource = source,
                ground = ground,
                loadingSource = null,
                map = map,
                mapCredit = mapCredit,
                pendingMap = null,
                photoFrame = WalkSharePhotoFrame(),
                // A map draws the trail, so the route box and its options go.
                selectedWidget = current.selectedWidget.takeUnless {
                    map != null && it == WalkShareWidget.ROUTE
                }
            )
        }
    }

    private fun exportCard() {
        val snapshot = uiState.value
        val bitmap = snapshot.picture?.asAndroidBitmap()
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
            mapCredit = snapshot.mapCredit
        )
        val generation = ++exportGeneration
        exportJob?.cancel()
        sessionState.update { it.copy(isExporting = true, exportFailed = false) }
        exportJob = viewModelScope.launch {
            val result = cardExporter.export(request)
            if (generation != exportGeneration) return@launch
            sessionState.update { current ->
                result.fold(
                    onSuccess = { prepared -> current.copy(isExporting = false, pendingSharePhoto = prepared) },
                    onFailure = { current.copy(isExporting = false, exportFailed = true) }
                )
            }
        }
    }

    private data class PreparedShareRoute(val profile: RouteProfile, val revision: String)

    private data class DomainSnapshot(
        val hike: Hike?,
        val walk: HikeWalk?,
        val prepared: PreparedShareRoute?,
        val isRouteReady: Boolean = hike != null && walk != null && prepared != null,
        val offeredPhotos: List<HikePhoto>,
        val figures: WalkShareFigures?,
        val drawings: TrailDrawings
    ) {
        fun mapSubject(format: WalkShareFormat, settings: UserSettings) = MapSubject(
            shape = drawings.shape,
            track = drawings.track,
            tintHex = hike?.tintHex ?: RouteTint.DEFAULT_HEX,
            look = WalkShareMapLook.forMapStyle(settings.mapStyleId),
            format = format
        )
    }

    /** The trail as the card draws it: the line, its heights, and its coordinates for a real map. */
    private data class TrailDrawings(
        val shape: WalkShareRouteShape = WalkShareRouteShape.Empty,
        val elevation: WalkShareElevationShape = WalkShareElevationShape.Empty,
        val track: WalkShareMapTrack = WalkShareMapTrack.Empty
    )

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

        private fun prepareRoute(hike: Hike?): PreparedShareRoute? {
            val route = hike?.route
            if (route.isNullOrEmpty()) return null
            return PreparedShareRoute(
                profile = RouteProfile.from(route),
                revision = TrailWalkRecord.routeRevision(route)
            )
        }

        private fun snapshot(hike: Hike?, walk: HikeWalk?, prepared: PreparedShareRoute?): DomainSnapshot {
            val trailMatches = walk != null && prepared != null && walk.isAlong(prepared.revision)
            val drawings = if (walk != null && prepared != null) {
                TrailDrawings(
                    shape = WalkShareRouteShape.fromProfile(prepared.profile, walk, trailMatchesWalk = trailMatches),
                    elevation = WalkShareElevationShape.fromProfile(
                        prepared.profile,
                        walk,
                        trailMatchesWalk = trailMatches
                    ),
                    track = WalkShareMapTrack.fromProfile(prepared.profile, walk, trailMatchesWalk = trailMatches)
                )
            } else {
                TrailDrawings()
            }
            val figures = walk?.let {
                WalkShareFigures.from(
                    walk = it,
                    title = hike?.displayTitle.orEmpty(),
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
            return DomainSnapshot(
                hike = hike,
                walk = walk,
                prepared = prepared,
                offeredPhotos = offered,
                figures = figures,
                drawings = drawings
            )
        }
    }
}

/** What the trail's map is drawn of. */
internal data class MapSubject(
    val shape: WalkShareRouteShape,
    val track: WalkShareMapTrack,
    val tintHex: String,
    val look: WalkShareMapLook,
    val format: WalkShareFormat
) {
    companion object {
        fun of(state: WalkShareUiState, format: WalkShareFormat) = MapSubject(
            shape = state.shape,
            track = state.mapTrack,
            tintHex = state.tintHex,
            look = state.mapLook,
            format = format
        )
    }
}

private const val DEFAULT_TINT_ARGB = 0xFF2E7D32.toInt()

private fun tintArgb(tintHex: String): Int =
    parseHexColorOrDefault(tintHex, Color(DEFAULT_TINT_ARGB)).toOpaque().toArgb()
