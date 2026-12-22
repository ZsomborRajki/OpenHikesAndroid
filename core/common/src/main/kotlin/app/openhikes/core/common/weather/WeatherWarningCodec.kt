package app.openhikes.core.common.weather

import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PostedWeatherWarning
import kotlinx.serialization.json.Json

/**
 * JSON for the severe-weather warning a notification's intent carries, and for the one kept on disk.
 *
 * The earlier issues a warning replaces are left out: nothing reads them after it was announced, and
 * an authority may list a long chain of them, while an intent has little room.
 */
object WeatherWarningCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(warning: OpenedWeatherWarning): String =
        json.encodeToString(OpenedWeatherWarning.serializer(), warning.withoutReplacedIds())

    /** The warning in [raw], or `null` when there is none that can be read. */
    fun decode(raw: String?): OpenedWeatherWarning? = raw?.let {
        runCatching { json.decodeFromString(OpenedWeatherWarning.serializer(), it) }.getOrNull()
    }

    fun encodePosted(posted: PostedWeatherWarning): String = json.encodeToString(
        PostedWeatherWarning.serializer(),
        posted.copy(warning = posted.warning.withoutReplacedIds())
    )

    fun decodePosted(raw: String): PostedWeatherWarning? =
        runCatching { json.decodeFromString(PostedWeatherWarning.serializer(), raw) }.getOrNull()

    private fun OpenedWeatherWarning.withoutReplacedIds() = copy(alert = alert.copy(replacesIds = emptyList()))
}
