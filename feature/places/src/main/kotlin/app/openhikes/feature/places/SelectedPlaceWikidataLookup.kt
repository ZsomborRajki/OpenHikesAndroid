package app.openhikes.feature.places

import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.model.WikidataPlace
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Selection-scoped wrapper around [WikidataPlaceLookup] for place-card surfaces.
 *
 * Cancels any in-flight lookup when the selection changes, switches to a place without a Wikidata
 * item, or closes, and guards publication with a monotonic selection token so a late reply or
 * failure from an earlier selection can never overwrite the active card.
 */
internal class SelectedPlaceWikidataLookup(private val scope: CoroutineScope, private val lookup: WikidataPlaceLookup) {
    private val placeState = MutableStateFlow<WikidataPlace?>(null)
    val place: StateFlow<WikidataPlace?> = placeState.asStateFlow()

    private val activeToken = AtomicLong(0L)
    private var activeJob: Job? = null

    private var selectionMade = false

    /** A card restored from a saved ID has no tap to start its lookup. Wait for its row. */
    fun restoreIfNeeded(card: SelectedAroundCard?) {
        if (!selectionMade && card != null) select(card.row.place.osm?.wikidata)
    }

    fun select(wikidataItem: String?) {
        selectionMade = true
        activeJob?.cancel()
        activeJob = null
        val token = activeToken.incrementAndGet()
        if (wikidataItem == null) {
            placeState.value = null
            return
        }
        if (placeState.value?.item != wikidataItem) {
            placeState.value = null
        }
        activeJob = scope.launch {
            val cached = lookup.cached(wikidataItem)
            if (!isCurrent(token)) return@launch
            placeState.value = cached
            val resolved = lookup.lookup(wikidataItem)
            if (!isCurrent(token)) return@launch
            placeState.value = resolved
        }
    }

    fun clear() {
        select(null)
    }

    private fun CoroutineScope.isCurrent(token: Long): Boolean = isActive && activeToken.get() == token
}
