package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.weather.WeatherReadingCodec
import app.openhikes.core.model.StoredWeatherReading
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Persists the single last successful [StoredWeatherReading] across app launches so the floating
 * weather badge appears immediately on cold launch rather than waiting for GPS and network.
 */
interface WeatherReadingStore {
    suspend fun load(): StoredWeatherReading?

    suspend fun save(reading: StoredWeatherReading)
}

/**
 * Atomic no-backup file store for [StoredWeatherReading].
 */
internal class FileWeatherReadingStore(
    private val file: File,
    private val launchConfigHolder: LaunchConfigHolder,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : WeatherReadingStore {
    private val ioMutex = Mutex()

    override suspend fun load(): StoredWeatherReading? = withContext(ioDispatcher) {
        if (shouldSkipPersistence()) return@withContext null
        ioMutex.withLock {
            if (!file.isFile) return@withLock null
            val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return@withLock null
            WeatherReadingCodec.decode(raw)
        }
    }

    override suspend fun save(reading: StoredWeatherReading) {
        if (shouldSkipPersistence()) return
        withContext(ioDispatcher) {
            ioMutex.withLock {
                runCatching {
                    file.parentFile?.mkdirs()
                    val encoded = WeatherReadingCodec.encode(reading)
                    val tempFile = File(file.parentFile, "${file.name}.tmp")
                    tempFile.writeText(encoded, Charsets.UTF_8)
                    if (!tempFile.renameTo(file)) {
                        file.writeText(encoded, Charsets.UTF_8)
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
    }
}
