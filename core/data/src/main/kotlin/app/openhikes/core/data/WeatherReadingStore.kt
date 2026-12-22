package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.weather.WeatherReadingCodec
import app.openhikes.core.common.weather.WeatherWarningCodec
import app.openhikes.core.model.PostedWeatherWarning
import app.openhikes.core.model.StoredWeatherReading
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Persists the single last successful [StoredWeatherReading] across app launches so the home
 * sheet's weather chip appears immediately on cold launch rather than waiting for GPS and network.
 */
interface WeatherReadingStore {
    suspend fun load(): StoredWeatherReading?

    suspend fun save(reading: StoredWeatherReading)

    /** The warning last kept with [saveWarning], or `null`. */
    suspend fun loadWarning(): PostedWeatherWarning? = null

    /** Keeps [posted] in place of the one kept before; `null` deletes it. */
    suspend fun saveWarning(posted: PostedWeatherWarning?) = Unit
}

/**
 * Atomic no-backup file store for [StoredWeatherReading], and beside it, in a file of its own, for
 * the one [PostedWeatherWarning].
 */
internal class FileWeatherReadingStore(
    private val file: File,
    private val launchConfigHolder: LaunchConfigHolder,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : WeatherReadingStore {
    private val warningFile = File(file.parentFile, "${file.nameWithoutExtension}_$WARNING_FILE_SUFFIX")
    private val ioMutex = Mutex()

    override suspend fun load(): StoredWeatherReading? = read(file)?.let(WeatherReadingCodec::decode)

    override suspend fun save(reading: StoredWeatherReading) = write(file) { WeatherReadingCodec.encode(reading) }

    override suspend fun loadWarning(): PostedWeatherWarning? =
        read(warningFile)?.let(WeatherWarningCodec::decodePosted)

    override suspend fun saveWarning(posted: PostedWeatherWarning?) {
        if (posted != null) {
            write(warningFile) { WeatherWarningCodec.encodePosted(posted) }
        } else {
            withContext(ioDispatcher) { ioMutex.withLock { warningFile.delete() } }
        }
    }

    private suspend fun read(from: File): String? = withContext(ioDispatcher) {
        if (shouldSkipPersistence()) return@withContext null
        ioMutex.withLock {
            if (from.isFile) runCatching { from.readText(Charsets.UTF_8) }.getOrNull() else null
        }
    }

    private suspend fun write(to: File, encode: () -> String) {
        if (shouldSkipPersistence()) return
        withContext(ioDispatcher) {
            ioMutex.withLock {
                runCatching {
                    to.parentFile?.mkdirs()
                    val encoded = encode()
                    val tempFile = File(to.parentFile, "${to.name}.tmp")
                    tempFile.writeText(encoded, Charsets.UTF_8)
                    if (!tempFile.renameTo(to)) {
                        to.writeText(encoded, Charsets.UTF_8)
                        tempFile.delete()
                    }
                }.onFailure { error ->
                    if (error !is IOException) throw error
                }
            }
        }
    }

    private fun shouldSkipPersistence(): Boolean {
        val config = launchConfigHolder.current.value
        return config.isUiTesting && config.weatherScenarioName == null
    }

    companion object {
        const val FILE_NAME = "weather_last_reading.json"
        private const val WARNING_FILE_SUFFIX = "posted_warning.json"
    }
}
