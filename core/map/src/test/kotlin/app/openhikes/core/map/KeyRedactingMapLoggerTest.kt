package app.openhikes.core.map

import android.util.Log
import app.openhikes.core.model.MapProviderKeys
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.maplibre.compose.logging.MapLogLevel

class KeyRedactingMapLoggerTest {
    private val logger = KeyRedactingMapLogger(
        keys = MapProviderKeys(stadiaApiKey = "stadia-demo-key", thunderforestApiKey = "thunder demo"),
        write = { _, _ -> }
    )

    @Test
    fun aLineNamingAKeyedRequestShowsNoKey() {
        val line = logger.line(
            category = null,
            message = "Failed to answer the resource request for " +
                "https://tiles.stadiamaps.com/tiles/outdoors/15/1/2.png?api_key=stadia-demo-key",
            throwable = null
        )

        assertThat(line).doesNotContain("stadia-demo-key")
        assertThat(line).contains("api_key=<key>")
    }

    @Test
    fun aKeyIsBlankedInItsUrlFormAndInTheStackTraceToo() {
        val line = logger.line(
            category = "Style",
            message = "https://tile.thunderforest.com/outdoors/1/2/3.png?apikey=thunder+demo",
            throwable = IllegalStateException("thunder demo")
        )

        assertThat(line).startsWith("[Style] ")
        assertThat(line).doesNotContain("thunder+demo")
        assertThat(line).doesNotContain("thunder demo")
        assertThat(line).contains(IllegalStateException::class.java.name)
    }

    @Test
    fun aLineWithNoKeyReadsAsMapLibreWroteIt() {
        val keyless = KeyRedactingMapLogger(keys = MapProviderKeys.Empty, write = { _, _ -> })

        assertThat(keyless.line("Style", "Failed to load tile 14/1/2", null))
            .isEqualTo("[Style] Failed to load tile 14/1/2")
    }

    @Test
    fun eachLevelKeepsItsLogcatPriority() {
        assertThat(KeyRedactingMapLogger.priorityOf(MapLogLevel.Error)).isEqualTo(Log.ERROR)
        assertThat(KeyRedactingMapLogger.priorityOf(MapLogLevel.Warning)).isEqualTo(Log.WARN)
        assertThat(KeyRedactingMapLogger.priorityOf(MapLogLevel.Info)).isEqualTo(Log.INFO)
        assertThat(KeyRedactingMapLogger.priorityOf(MapLogLevel.Debug)).isEqualTo(Log.DEBUG)
    }
}
