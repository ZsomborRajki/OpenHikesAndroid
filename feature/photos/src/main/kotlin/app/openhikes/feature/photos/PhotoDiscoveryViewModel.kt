package app.openhikes.feature.photos

import android.util.LruCache
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.PickedPhotoMatchReader
import app.openhikes.core.data.PickedPhotoRead
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhotoSearchPlan
import app.openhikes.core.model.LibraryPhotoMatch
import app.openhikes.core.model.PhotoLibraryAsset
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Reviews only the photos returned by the picker. Picker URIs and previews live in this screen's
 * ViewModel. Originals are copied into the hike only on Add, through the fingerprint-checked
 * repository path shared with discovery's existing photo IDs.
 */
@HiltViewModel(assistedFactory = PhotoDiscoveryViewModel.Factory::class)
class PhotoDiscoveryViewModel @AssistedInject constructor(
    @Assisted rawHikeId: String,
    private val hikeRepository: HikeRepository,
    private val reader: PickedPhotoMatchReader,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(rawHikeId: String): PhotoDiscoveryViewModel
    }

    private val hikeId = HikeId(rawHikeId)
    private val stateFlow = MutableStateFlow(PhotoDiscoveryUiState())
    private var observation: Job? = null
    private var hike: MatchPlan? = null
    private var reviewedFingerprint: Long? = null
    private var busy = false
    private var reviewRevision = 0L
    private var hasPickedPhotos = false
    private var photoReadFailed = false
    private var importFailed = false
    private var pickRevision = 0L
    private var pendingPickerUris = emptyList<String>()
    private val picks = LinkedHashMap<String, ChosenPhoto>()
    private val thumbnails = object : LruCache<String, ByteArray>(THUMBNAIL_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }
    private val deselected = HashSet<String>()

    val uiState: StateFlow<PhotoDiscoveryUiState> = stateFlow.asStateFlow()

    init {
        observeHike()
    }

    fun onAction(action: PhotoDiscoveryAction) {
        when (action) {
            is PhotoDiscoveryAction.PickedPhotos -> inspectPicks(action.uris)
            is PhotoDiscoveryAction.ToggleSelection -> toggleSelection(action.assetId)
            PhotoDiscoveryAction.ToggleSelectAll -> toggleSelectAll()
            PhotoDiscoveryAction.AddSelected -> importSelected()
            PhotoDiscoveryAction.RetryLoad -> observeHike()
            PhotoDiscoveryAction.PickerUnavailable -> pickerUnavailable()
        }
    }

    suspend fun loadDiscoveryThumbnail(localIdentifier: String): ByteArray? {
        val photo = picks[localIdentifier] ?: return null
        return thumbnails.get(photo.contentDigest)
            ?: reader.readThumbnail(photo.uri, localIdentifier, photo.contentDigest)
                ?.also { thumbnails.put(photo.contentDigest, it) }
    }

    private fun observeHike() {
        observation?.cancel()
        stateFlow.update { it.copy(phase = PhotoDiscoveryPhase.Loading) }
        observation = viewModelScope.launch {
            combine(hikeRepository.observeHike(hikeId), hikeRepository.observeWalks(hikeId)) { current, walks ->
                current?.let {
                    val plan = withContext(defaultDispatcher) { HikePhotoSearchPlan.build(current.route, walks) }
                    MatchPlan(plan, current.importedPhotoAssetIdentifiers)
                }
            }.catch { error ->
                if (error !is IOException && error !is IllegalStateException) throw error
                hike = null
                stateFlow.update { it.copy(phase = PhotoDiscoveryPhase.ReadFailed) }
            }.collect { next ->
                hike = next
                if (next == null) {
                    pendingPickerUris = emptyList()
                    stateFlow.update { it.copy(shouldClose = true) }
                } else if (!busy) {
                    val pending = pendingPickerUris
                    pendingPickerUris = emptyList()
                    if (pending.isNotEmpty() && !next.plan.isEmpty) {
                        inspectPicks(pending)
                    } else {
                        publishReview(next)
                    }
                }
            }
        }
    }

    private fun inspectPicks(uris: List<String>) {
        if (uris.isEmpty() || busy || stateFlow.value.shouldClose) return
        if (hike?.plan?.isEmpty == true) return
        if (hike == null) {
            // Activity Result may deliver a restored pick before this ViewModel has loaded the hike.
            pendingPickerUris = uris
        } else {
            startInspection(uris)
        }
    }

    private fun startInspection(uris: List<String>) {
        busy = true
        reviewRevision++
        hasPickedPhotos = true
        photoReadFailed = false
        importFailed = false
        stateFlow.update { it.copy(phase = PhotoDiscoveryPhase.Matching) }
        viewModelScope.launch {
            val zone = ZoneId.systemDefault()
            for (uri in uris.distinct()) {
                // A re-picked URI may now resolve to another asset or have lost its capture time.
                picks.values.removeAll { it.uri == uri }
                when (val item = reader.inspect(uri, zone)) {
                    is PickedPhotoRead.Candidate -> {
                        picks[item.asset.localIdentifier] = ChosenPhoto(uri, item.asset, item.contentDigest)
                        thumbnails.put(item.contentDigest, item.thumbnailBytes)
                    }
                    PickedPhotoRead.Unreadable -> photoReadFailed = true
                    PickedPhotoRead.NoCaptureTime -> Unit
                }
            }
            pickRevision++
            finishWork()
        }
    }

    private fun pickerUnavailable() {
        if (busy) return
        photoReadFailed = true
        hasPickedPhotos = true
        viewModelScope.launch { hike?.let { publishReview(it) } }
    }

    private suspend fun publishReview(snapshot: MatchPlan) {
        val revision = ++reviewRevision
        val assets = picks.values.map { it.asset }
        val matches = withContext(defaultDispatcher) {
            snapshot.plan.matches(assets, snapshot.importedIds, requireActiveCaptureTime = true)
        }
        // An iteration from the library observer can overlap the work started by a picker result.
        if (busy || snapshot !== hike) return
        if (revision != reviewRevision || stateFlow.value.shouldClose) return
        reviewedFingerprint = snapshot.plan.fingerprint
        val phase = when {
            snapshot.plan.isEmpty -> PhotoDiscoveryPhase.Unsupported
            !hasPickedPhotos -> PhotoDiscoveryPhase.Choose
            matches.isEmpty() -> PhotoDiscoveryPhase.Empty(photoReadFailed)
            else -> PhotoDiscoveryPhase.Results(
                matches = matches,
                selectedIds = matches.map { it.id }.filterNot { it in deselected }.toSet(),
                photoReadFailed = photoReadFailed,
                importFailed = importFailed,
                pickRevision = pickRevision
            )
        }
        stateFlow.update { it.copy(phase = phase) }
    }

    private fun toggleSelection(assetId: String) {
        val results = stateFlow.value.phase as? PhotoDiscoveryPhase.Results ?: return
        if (results.matches.none { it.id == assetId }) return
        val selected = if (assetId in results.selectedIds) {
            deselected.add(assetId)
            results.selectedIds - assetId
        } else {
            deselected.remove(assetId)
            results.selectedIds + assetId
        }
        stateFlow.update { it.copy(phase = results.copy(selectedIds = selected)) }
    }

    private fun toggleSelectAll() {
        val results = stateFlow.value.phase as? PhotoDiscoveryPhase.Results ?: return
        val ids = results.matches.mapTo(HashSet()) { it.id }
        val selected = if (results.allSelected) {
            deselected.addAll(ids)
            emptySet()
        } else {
            deselected.removeAll(ids)
            ids
        }
        stateFlow.update { it.copy(phase = results.copy(selectedIds = selected)) }
    }

    private fun importSelected() {
        val results = stateFlow.value.phase as? PhotoDiscoveryPhase.Results
        val fingerprint = reviewedFingerprint
        if (busy || results == null || fingerprint == null) return
        val targets = results.matches.filter { it.id in results.selectedIds }
        if (targets.isEmpty()) return
        busy = true
        reviewRevision++
        importFailed = false
        stateFlow.update { it.copy(phase = PhotoDiscoveryPhase.Importing(0, targets.size)) }
        viewModelScope.launch { importMatches(targets, fingerprint, allSelected = results.allSelected) }
    }

    private suspend fun importMatches(targets: List<LibraryPhotoMatch>, fingerprint: Long, allSelected: Boolean) {
        var imported = 0
        for ((index, match) in targets.withIndex()) {
            stateFlow.update { it.copy(phase = PhotoDiscoveryPhase.Importing(index, targets.size)) }
            val chosen = checkNotNull(picks[match.id])
            val bytes = reader.readForImport(chosen.uri, match.id, chosen.contentDigest)
            val result = bytes?.let { hikeRepository.addDiscoveredPhoto(hikeId, it, match, fingerprint) }
            when {
                result == null || result.isFailure -> importFailed = true
                result.getOrNull() == null -> break // Route changed. Review against its new plan.
                else -> {
                    picks.remove(match.id)
                    imported++
                }
            }
        }
        if (allSelected && imported == targets.size) stateFlow.update { it.copy(shouldClose = true) }
        finishWork()
    }

    private suspend fun finishWork() {
        busy = false
        hike?.let { publishReview(it) }
    }

    private data class MatchPlan(val plan: HikePhotoSearchPlan, val importedIds: Set<String>)

    private data class ChosenPhoto(val uri: String, val asset: PhotoLibraryAsset, val contentDigest: String)

    private companion object {
        const val THUMBNAIL_CACHE_BYTES = 2 * 1024 * 1024
    }
}
