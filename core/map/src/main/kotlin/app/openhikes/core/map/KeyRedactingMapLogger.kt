package app.openhikes.core.map

import android.util.Log
import app.openhikes.core.model.MapApiKeySlot
import app.openhikes.core.model.MapProviderKeys
import java.net.URLEncoder
import kotlin.text.Charsets.UTF_8
import org.maplibre.compose.logging.MapLogLevel
import org.maplibre.compose.logging.MapLogRecord
import org.maplibre.compose.logging.MapLogger

/**
 * Writes MapLibre's log lines to logcat as MapLibre Compose's own logger does, with the app's map
 * provider keys blanked out. Those lines can name a request's URL (MapLibre Compose names it when a
 * load ends just as the map drops the request), and a Stadia Maps or Thunderforest URL carries the
 * app's key for that provider, which a log must never show.
 */
internal class KeyRedactingMapLogger(
    keys: MapProviderKeys,
    private val write: (priority: Int, line: String) -> Unit = { priority, line -> Log.println(priority, TAG, line) }
) : MapLogger {
    /** Each key as it is, and as it reads in a URL. */
    private val secrets: List<String> = MapApiKeySlot.entries
        .mapNotNull { keys.keyFor(it) }
        .flatMap { listOf(it, URLEncoder.encode(it, UTF_8)) }
        .distinct()

    override fun log(record: MapLogRecord) {
        write(priorityOf(record.level), line(record.category, record.message, record.throwable))
    }

    /** The line MapLibre Compose would write, with every key blanked out. */
    fun line(category: String?, message: String, throwable: Throwable?): String {
        val text = if (category == null) message else "[$category] $message"
        val trace = throwable?.let { "\n" + it.stackTraceToString() }.orEmpty()
        return secrets.fold(text + trace) { line, secret -> line.replace(secret, REDACTED) }
    }

    companion object {
        /** MapLibre Compose's own tag, so its lines read as before. */
        const val TAG = "maplibre-compose"
        const val REDACTED = "<key>"

        fun priorityOf(level: MapLogLevel): Int = when {
            level >= MapLogLevel.Error -> Log.ERROR
            level >= MapLogLevel.Warning -> Log.WARN
            level >= MapLogLevel.Info -> Log.INFO
            else -> Log.DEBUG
        }
    }
}
