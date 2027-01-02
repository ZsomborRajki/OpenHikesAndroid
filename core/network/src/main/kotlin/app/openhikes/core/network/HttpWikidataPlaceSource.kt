package app.openhikes.core.network

import android.os.LocaleList
import app.openhikes.core.common.places.CommonsNamedFileAnswer
import app.openhikes.core.common.places.CommonsPhotoQuery
import app.openhikes.core.common.places.WikidataApiException
import app.openhikes.core.common.places.WikidataEntity
import app.openhikes.core.common.places.WikidataQuery
import app.openhikes.core.model.WikidataFetchResult
import app.openhikes.core.model.WikidataPhoto
import app.openhikes.core.model.WikidataPlace
import app.openhikes.core.model.WikidataPlaceSource
import app.openhikes.core.model.WikipediaArticle
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Fetches Wikidata entity links, Wikipedia REST summaries, and Wikimedia Commons thumbnails on
 * demand while honoring interactive network / Data Saver policy and Wikimedia User-Agent rules.
 *
 * Wikidata is asked once for the articles in every language of [WikidataQuery.languages], and only
 * the first of those it has is then fetched, so a second language costs no request of its own.
 */
@Singleton
internal class HttpWikidataPlaceSource(
    private val wikimedia: WikimediaRequests,
    private val preferredLanguageTags: () -> List<String>
) : WikidataPlaceSource {
    /** Asks in the phone's languages in the hiker's order, the one chosen for the app first. */
    @Inject
    constructor(wikimedia: WikimediaRequests) : this(
        wikimedia = wikimedia,
        preferredLanguageTags = { LocaleList.getDefault().toLanguageTags().split(',') }
    )

    override suspend fun place(item: String): WikidataFetchResult {
        val languages = WikidataQuery.languages(preferredLanguageTags())
        val entity = fetchEntity(item, languages) ?: return WikidataFetchResult.Failed("entity_failed")
        return resolveDetails(item, entity, languages)
    }

    override suspend fun retryPhoto(place: WikidataPlace, fileName: String): WikidataFetchResult =
        when (val photo = fetchPhoto(fileName)) {
            is PhotoOutcome.Resolved -> WikidataFetchResult.Found(place.copy(photo = photo.photo, isComplete = true))
            PhotoOutcome.Failed -> WikidataFetchResult.Failed("photo_failed")
        }

    private suspend fun resolveDetails(
        item: String,
        entity: WikidataEntity,
        languages: List<String>
    ): WikidataFetchResult = coroutineScope {
        val photo = async { fetchPhoto(entity.image) }
        when (val article = fetchArticle(entity, languages)) {
            ArticleOutcome.Failed -> {
                photo.cancel()
                WikidataFetchResult.Failed("article_failed")
            }
            is ArticleOutcome.Resolved -> combineOutcomes(item, article.article, photo.await(), entity.image)
        }
    }

    private fun combineOutcomes(
        item: String,
        article: WikipediaArticle?,
        photoOutcome: PhotoOutcome,
        fileName: String?
    ): WikidataFetchResult = when (photoOutcome) {
        is PhotoOutcome.Resolved -> WikidataFetchResult.Found(
            WikidataPlace.createOrNull(item = item, article = article, photo = photoOutcome.photo)
        )
        PhotoOutcome.Failed -> if (article != null) {
            WikidataFetchResult.Found(
                WikidataPlace(item = item, article = article, photo = null, isComplete = false),
                pendingPhotoFileName = fileName
            )
        } else {
            WikidataFetchResult.Failed("photo_failed")
        }
    }

    private suspend fun fetchEntity(item: String, languages: List<String>): WikidataEntity? =
        wikimedia.json(WikidataQuery.entityUrl(item, languages)) { response ->
            if (response.isSuccessful) {
                try {
                    WikidataQuery.decodeEntity(response.body.bytes())
                } catch (_: WikidataApiException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            } else {
                null
            }
        }

    private suspend fun fetchArticle(entity: WikidataEntity, languages: List<String>): ArticleOutcome {
        val article = entity.articleIn(languages)
        val url = article?.let { (language, title) -> WikidataQuery.summaryUrl(title, language) }
        if (article == null || url == null) return ArticleOutcome.Resolved(null)
        return wikimedia.json(url) { response ->
            when {
                response.code == HTTP_NOT_FOUND -> ArticleOutcome.Resolved(null)
                response.isSuccessful -> try {
                    ArticleOutcome.Resolved(WikidataQuery.decodeArticle(response.body.bytes(), article.first))
                } catch (_: IllegalArgumentException) {
                    ArticleOutcome.Failed
                }
                else -> ArticleOutcome.Failed
            }
        } ?: ArticleOutcome.Failed
    }

    private suspend fun fetchPhoto(fileName: String?): PhotoOutcome {
        if (fileName == null) return PhotoOutcome.Resolved(null)
        val answer = wikimedia.commonsApi(CommonsPhotoQuery.imageInfoUrl(fileName)) { response ->
            if (response.isSuccessful) {
                try {
                    CommonsPhotoQuery.decodeNamedFile(response.body.bytes())
                } catch (_: IllegalArgumentException) {
                    null
                }
            } else {
                null
            }
        }
        return when (answer) {
            null -> PhotoOutcome.Failed
            CommonsNamedFileAnswer.Refused -> PhotoOutcome.Resolved(null)
            is CommonsNamedFileAnswer.File -> {
                val bytes = wikimedia.commonsImage(answer.file.thumbnailUrl) { response ->
                    if (response.isSuccessful) response.body.bytes() else null
                }
                if (bytes != null && CommonsPhotoQuery.isValidImageBytes(bytes)) {
                    PhotoOutcome.Resolved(WikidataPhoto(credit = answer.file.credit, imageBytes = bytes))
                } else {
                    PhotoOutcome.Failed
                }
            }
        }
    }

    private sealed interface ArticleOutcome {
        data class Resolved(val article: WikipediaArticle?) : ArticleOutcome

        data object Failed : ArticleOutcome
    }

    private sealed interface PhotoOutcome {
        data class Resolved(val photo: WikidataPhoto?) : PhotoOutcome

        data object Failed : PhotoOutcome
    }

    private companion object {
        const val HTTP_NOT_FOUND = 404
    }
}
