package app.openhikes.core.network

import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * Leaves an answer's `Retry-After` to the code that made the request. OkHttp acts on it first: it
 * sends the request again at once on a `503` with `Retry-After: 0`, and throws a
 * [NumberFormatException], which no caller expects, on a `408` or `503` whose delay does not fit an
 * `Int`. So its follow-up logic, which runs between the two interceptors, is shown a delay it only
 * ever answers by doing nothing, and the caller gets the header back as it was sent.
 */
internal fun OkHttpClient.Builder.keepRetryAfterFromOkHttp(): OkHttpClient.Builder = this
    .addInterceptor { chain ->
        val response = chain.proceed(chain.request())
        val sent = response.header(SENT_RETRY_AFTER_HEADER)
        if (sent == null) response else response.withRetryAfter(sent).removeHeader(SENT_RETRY_AFTER_HEADER).build()
    }
    .addNetworkInterceptor { chain ->
        val response = chain.proceed(chain.request())
        val sent = response.header(RETRY_AFTER_HEADER)
        if (sent == null) response else response.withRetryAfter("1").header(SENT_RETRY_AFTER_HEADER, sent).build()
    }

private fun Response.withRetryAfter(value: String): Response.Builder = newBuilder().header(RETRY_AFTER_HEADER, value)

private const val RETRY_AFTER_HEADER = "Retry-After"
private const val SENT_RETRY_AFTER_HEADER = "X-OpenHikes-Sent-Retry-After"
