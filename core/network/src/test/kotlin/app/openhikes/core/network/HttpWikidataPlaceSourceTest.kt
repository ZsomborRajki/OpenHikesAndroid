package app.openhikes.core.network

import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.WikidataFetchResult
import app.openhikes.core.model.WikipediaArticle
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HttpWikidataPlaceSourceTest {
    private val sent = CopyOnWriteArrayList<HttpUrl>()

    @Test
    fun anArticleInTheSecondLanguageIsShownWhenTheFirstHasNone() = runTest {
        val article = article(languages = listOf("hu-HU", "de-DE", "fr-FR"), linked = listOf("de", "en", "fr"))

        assertThat(article?.language).isEqualTo("de")
        assertThat(sent.map { it.host }).containsExactly("www.wikidata.org", "de.wikipedia.org").inOrder()
        assertThat(sent.first().queryParameter("sitefilter")).isEqualTo("huwiki|dewiki|enwiki")
    }

    @Test
    fun theFirstLanguageWinsAndTheSecondIsNotAsked() = runTest {
        val article = article(languages = listOf("hu-HU", "de-DE"), linked = listOf("de", "en", "hu"))

        assertThat(article?.language).isEqualTo("hu")
        assertThat(sent.map { it.host }).containsExactly("www.wikidata.org", "hu.wikipedia.org").inOrder()
    }

    @Test
    fun englishIsShownWhenNeitherLanguageHasAnArticle() = runTest {
        assertThat(article(languages = listOf("hu-HU", "de-DE"), linked = listOf("en"))?.language).isEqualTo("en")
    }

    @Test
    fun nothingIsSentUnderDataSaver() = runTest {
        val saving = TileNetworkConditions(isMetered = true, isDataSaverEnabled = true)

        assertThat(source(listOf("hu-HU", "de-DE"), listOf("de"), saving).place("Q1"))
            .isInstanceOf(WikidataFetchResult.Failed::class.java)
        assertThat(sent).isEmpty()
    }

    private suspend fun TestScope.article(languages: List<String>, linked: List<String>): WikipediaArticle? =
        (source(languages, linked).place("Q1") as WikidataFetchResult.Found).place?.article

    /** A source whose place has an article in each of the [linked] languages, and no picture. */
    private fun TestScope.source(
        languages: List<String>,
        linked: List<String>,
        conditions: TileNetworkConditions = TileNetworkConditions()
    ): HttpWikidataPlaceSource {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            sent.add(url)
            val body = if (url.host == "www.wikidata.org") entity(linked) else summary(url.host)
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("Test response")
                .body(body.toResponseBody())
                .build()
        }.build()
        val policy = FixedPolicy(conditions)
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val wikimedia = WikimediaRequests(client, policy, CommonsRequestGate(TestClock()), dispatcher)
        return HttpWikidataPlaceSource(wikimedia) { languages }
    }

    private fun entity(linked: List<String>): String {
        val links = linked.joinToString(",") { """"${it}wiki":{"title":"Falls"}""" }
        return """{"entities":{"Q1":{"sitelinks":{$links}}}}"""
    }

    private fun summary(host: String): String = """
        {"type":"standard","title":"Falls","extract":"A waterfall near the trail.",
         "content_urls":{"desktop":{"page":"https://$host/wiki/Falls"}}}
    """.trimIndent()

    private class FixedPolicy(conditions: TileNetworkConditions) : TileNetworkPolicy {
        override val conditions = MutableStateFlow(conditions)
        override val allowsInteractiveRequests = MutableStateFlow(!conditions.isDataSaverEnabled)

        override fun decide(purpose: TileNetworkPurpose) =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value)
    }
}
