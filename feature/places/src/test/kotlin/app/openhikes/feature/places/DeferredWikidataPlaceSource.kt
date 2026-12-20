package app.openhikes.feature.places

import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.WikidataFetchResult
import app.openhikes.core.model.WikidataPhoto
import app.openhikes.core.model.WikidataPlace
import app.openhikes.core.model.WikidataPlaceSource
import app.openhikes.core.model.WikipediaArticle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal class DeferredWikidataPlaceSource : WikidataPlaceSource {
    private data class Pending(val deferred: CompletableDeferred<WikidataFetchResult>, val ignoreCancellation: Boolean)

    private val queues = HashMap<String, ArrayDeque<Pending>>()
    private val callCounts = HashMap<String, Int>()
    private val cancellationCounts = HashMap<String, Int>()

    fun enqueue(item: String, ignoreCancellation: Boolean = false): CompletableDeferred<WikidataFetchResult> {
        val deferred = CompletableDeferred<WikidataFetchResult>()
        queues.getOrPut(item) { ArrayDeque() }.addLast(Pending(deferred, ignoreCancellation))
        return deferred
    }

    fun callsFor(item: String): Int = callCounts[item] ?: 0

    fun cancellationsFor(item: String): Int = cancellationCounts[item] ?: 0

    override suspend fun place(item: String): WikidataFetchResult {
        callCounts[item] = (callCounts[item] ?: 0) + 1
        val pending = queues[item]?.removeFirstOrNull()
            ?: error("No scripted Wikidata reply for $item")
        return if (pending.ignoreCancellation) {
            withContext(NonCancellable) { pending.deferred.await() }
        } else {
            try {
                pending.deferred.await()
            } catch (cancelled: CancellationException) {
                cancellationCounts[item] = cancellationsFor(item) + 1
                throw cancelled
            }
        }
    }
}

internal fun completeWikidataPlace(item: String, title: String, author: String): WikidataPlace = WikidataPlace(
    item = item,
    article = WikipediaArticle(
        title = title,
        extract = "$title is a limestone summit.",
        url = "https://en.wikipedia.org/wiki/${title.replace(' ', '_')}",
        language = "en"
    ),
    photo = WikidataPhoto(
        credit = CommonsPhotoCredit(
            author = author,
            license = CommonsPhotoLicense(
                name = "CC BY-SA 4.0",
                url = WikidataPlace.TEXT_LICENSE_URL,
                sourceUrl = "https://commons.wikimedia.org/wiki/File:$item.jpg"
            )
        ),
        imageBytes = byteArrayOf(1, 2, 3, 4)
    ),
    isComplete = true
)

internal fun incompleteWikidataPlace(item: String, title: String): WikidataPlace = WikidataPlace(
    item = item,
    article = WikipediaArticle(
        title = title,
        extract = "$title summary before photo loads.",
        url = "https://en.wikipedia.org/wiki/${title.replace(' ', '_')}",
        language = "en"
    ),
    photo = null,
    isComplete = false
)
