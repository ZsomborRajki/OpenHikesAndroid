package app.openhikes.core.network

import app.openhikes.core.common.OverpassRemarkKind
import app.openhikes.core.common.community.OverpassRemarkException as CuratedOverpassRemarkException
import app.openhikes.core.common.places.OverpassRemarkException as PlaceOverpassRemarkException
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.TileNetworkPurpose
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal enum class OverpassFailure {
    OFFLINE,
    RATE_LIMITED,
    UNAVAILABLE;

    fun toCuratedTrailOutage(): CuratedTrailOutage = when (this) {
        OFFLINE -> CuratedTrailOutage.OFFLINE
        RATE_LIMITED -> CuratedTrailOutage.RATE_LIMITED
        UNAVAILABLE -> CuratedTrailOutage.UNAVAILABLE
    }

    fun toPlaceSearchOutage(): PlaceSearchOutage = when (this) {
        OFFLINE -> PlaceSearchOutage.OFFLINE
        RATE_LIMITED -> PlaceSearchOutage.RATE_LIMITED
        UNAVAILABLE -> PlaceSearchOutage.UNAVAILABLE
    }
}

internal sealed interface OverpassOutcome<out T> {
    data class Success<T>(val value: T) : OverpassOutcome<T>

    data class Failed(val failure: OverpassFailure) : OverpassOutcome<Nothing>
}

/**
 * Single Overpass HTTP dispatcher shared by curated trails (listing, geometry pass, direct
 * preview) and places. Rechecks [TileNetworkPolicy] and [OverpassRetryDeadline] immediately before
 * every actual POST and applies one provider wait policy across all callers without automatic
 * retries.
 */
@Singleton
internal class OverpassClient @Inject constructor(
    @ManifestOkHttpClient private val httpClient: OkHttpClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val retryDeadline: OverpassRetryDeadline,
    @OverpassEndpointUrl private val endpointUrl: String
) {
    fun <T> execute(query: String, decode: (ByteArray) -> T): OverpassOutcome<T> {
        currentBlockFailure()?.let { return OverpassOutcome.Failed(it) }
        return try {
            val body = FormBody.Builder().add("data", query).build()
            val request = Request.Builder().url(endpointUrl).post(body).build()
            httpClient.newCall(request).execute().use { response ->
                handleResponse(response, decode)
            }
        } catch (_: IOException) {
            val failure = if (tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed) {
                OverpassFailure.UNAVAILABLE
            } else {
                OverpassFailure.OFFLINE
            }
            OverpassOutcome.Failed(failure)
        }
    }

    private fun <T> handleResponse(response: Response, decode: (ByteArray) -> T): OverpassOutcome<T> =
        when (response.code) {
            HTTP_OK -> decodePayload(response.body.bytes(), decode)
            RetryAfterParser.HTTP_TOO_MANY_REQUESTS -> {
                retryDeadline.recordRateLimit(response.header(RETRY_AFTER_HEADER))
                OverpassOutcome.Failed(OverpassFailure.RATE_LIMITED)
            }
            RetryAfterParser.HTTP_SERVICE_UNAVAILABLE, HTTP_GATEWAY_TIMEOUT -> {
                retryDeadline.recordBusy(response.header(RETRY_AFTER_HEADER))
                OverpassOutcome.Failed(OverpassFailure.RATE_LIMITED)
            }
            else -> OverpassOutcome.Failed(OverpassFailure.UNAVAILABLE)
        }

    private fun <T> decodePayload(bytes: ByteArray, decode: (ByteArray) -> T): OverpassOutcome<T> = try {
        OverpassOutcome.Success(decode(bytes))
    } catch (remark: CuratedOverpassRemarkException) {
        OverpassOutcome.Failed(handleRemark(remark.kind))
    } catch (remark: PlaceOverpassRemarkException) {
        OverpassOutcome.Failed(handleRemark(remark.kind))
    } catch (_: IllegalArgumentException) {
        OverpassOutcome.Failed(OverpassFailure.UNAVAILABLE)
    }

    private fun handleRemark(kind: OverpassRemarkKind): OverpassFailure = when (kind) {
        OverpassRemarkKind.QUOTA_REFUSED -> {
            retryDeadline.recordRateLimit()
            OverpassFailure.RATE_LIMITED
        }
        OverpassRemarkKind.BUSY_OR_ABORTED -> {
            retryDeadline.recordBusy()
            OverpassFailure.RATE_LIMITED
        }
        OverpassRemarkKind.OTHER -> OverpassFailure.UNAVAILABLE
    }

    private fun currentBlockFailure(): OverpassFailure? = when {
        !tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed -> OverpassFailure.OFFLINE
        retryDeadline.isCoolingDown() -> OverpassFailure.RATE_LIMITED
        else -> null
    }

    companion object {
        const val DEFAULT_ENDPOINT = "https://overpass-api.de/api/interpreter"
        private const val RETRY_AFTER_HEADER = "Retry-After"
        private const val HTTP_OK = 200
        private const val HTTP_GATEWAY_TIMEOUT = 504
    }
}
