package app.openhikes.core.data

import app.openhikes.core.model.WikidataFetchResult
import app.openhikes.core.model.WikidataPlace
import app.openhikes.core.model.WikidataPlaceSource
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * In-memory launch-scoped cache for Wikipedia/Wikidata place lookups.
 *
 * Wikipedia prose and Wikimedia Commons thumbnails stay strictly in memory for the current launch
 * (never persisted to Room or disk) so attribution and share-alike terms remain tied to the card
 * displaying them. Complete results and `null` ("nothing to show") are cached up to [CAPACITY];
 * failures are re-requested next open. An article that arrived without its photo is kept with the
 * Commons filename so the next open asks only for the photo.
 * A caller cancelled while its source reply was in flight commits nothing, so an abandoned request
 * that finishes late never overwrites the answer a newer request for the same item stored.
 */
@Singleton
class WikidataPlaceLookup @Inject constructor(private val source: WikidataPlaceSource) {
    private val mutex = Mutex()
    private val cache = LinkedHashMap<String, WikidataFetchResult.Found>()

    suspend fun cached(item: String): WikidataPlace? = mutex.withLock { cache[item]?.place }

    suspend fun lookup(item: String): WikidataPlace? {
        val existing = mutex.withLock { cache[item] }
        val place = existing?.place
        if (existing != null && place?.isComplete != false) return place
        val pendingPhoto = existing?.pendingPhotoFileName
        val result = if (place != null && pendingPhoto != null) {
            source.retryPhoto(place, pendingPhoto)
        } else {
            source.place(item)
        }
        return mutex.withLock {
            currentCoroutineContext().ensureActive()
            val latest = cache[item]
            when {
                latest != null && latest.place?.isComplete != false -> latest.place
                result is WikidataFetchResult.Found -> {
                    putBounded(item, result)
                    result.place
                }
                else -> latest?.place ?: place
            }
        }
    }

    private fun putBounded(item: String, entry: WikidataFetchResult.Found) {
        if (!cache.containsKey(item) && cache.size >= CAPACITY) {
            val oldest = cache.entries.firstOrNull()?.key
            if (oldest != null) {
                cache.remove(oldest)
            }
        }
        cache[item] = entry
    }

    companion object {
        const val CAPACITY = 32
    }
}
