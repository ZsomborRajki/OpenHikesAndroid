package app.openhikes.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.text.format.DateFormat
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.UserSettings
import dagger.Binds
import dagger.Module
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Gives the Trail and Trail Stats widgets their pictures in the launcher's widget picker.
 *
 * The picture is generated: Glance draws each widget's preview (a placeholder
 * walk, never a hike from the library) and hands it to the launcher, which keeps it across
 * restarts. So it is in the hiker's language and units, and it needs no image checked in for every
 * language. A static picture would have to be one or the other. Its colors are the launcher's to
 * resolve, as the placed widget's are, so it follows the theme with no new picture.
 *
 * **Published again when what is drawn into it changes.** It holds the language, the distance
 * unit, the 12/24-hour clock, and this build's look, so it is published at start when the launcher
 * has none, or when one of those differs from the picture last published
 * ([PicturePublisher.publishedKey]): after a change of language, a switch between kilometers and
 * miles or between the clocks, or an update of the app. Android
 * limits how often an app may publish one, and nothing else asks. A publish that is refused or
 * fails leaves the picker's last picture, or its plain icon, in place until the next of those tries
 * again: it is a picture, never worth a retry loop.
 *
 * **The picture is held by a job that waits.** Android drops an app's generated pictures whenever
 * one of its components is turned on or off, and WorkManager turns its reschedule receiver on when
 * the app has work waiting and off when it has none: so the picture went with the end of any job
 * (a cache sweep, a widget's redraw), and the picker showed the bare icon until the app next
 * started. [PicturePublisher.holdPicture] keeps one job waiting for good, a daily check
 * ([TrailStatsPictureWorker]) that publishes the picture again if the launcher lost it anyway, as an
 * update of the app does, so the receiver stays on and the picture stays put.
 */
@Singleton
class TrailStatsWidgetPreviews @Inject internal constructor(
    private val publisher: PicturePublisher,
    private val userSettingsRepository: UserSettingsRepository,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val started = AtomicBoolean(false)
    private val mutex = Mutex()

    @Volatile
    private var units: RegionalUnits? = null

    /** At start: publishes the picture unless the launcher holds this one, and again on a change of unit. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        publisher.holdPicture()
        applicationScope.launch(ioDispatcher) {
            userSettingsRepository.userSettings
                .catch { error -> if (error is IOException) emit(UserSettings()) else throw error }
                .map { it.units }
                .distinctUntilChanged()
                .collect { current ->
                    units = current
                    publishIfChanged()
                }
        }
    }

    /**
     * After a configuration change, a change of the system language, or of the 12/24-hour clock:
     * publishes it again if either changed.
     */
    fun onConfigurationChanged() {
        applicationScope.launch(ioDispatcher) { publishIfChanged() }
    }

    /** The daily check: publishes the picture again if the launcher has lost it or it is out of date. */
    suspend fun refresh() {
        if (units == null) {
            units = userSettingsRepository.userSettings
                .catch { error -> if (error is IOException) emit(UserSettings()) else throw error }
                .first()
                .units
        }
        publishIfChanged()
    }

    private suspend fun publishIfChanged() = mutex.withLock {
        val current = units ?: return@withLock
        val hasPicture = publisher.launcherHasPicture() ?: return@withLock
        val key = publisher.pictureKey(current)
        if (hasPicture && key == publisher.publishedKey()) return@withLock
        if (publisher.publish()) publisher.savePublishedKey(key)
    }

    /** What publishing the picture touches: the launcher, and a note of what was last published. */
    internal interface PicturePublisher {
        /** Whether the launcher holds a picture, or `null` where no launcher knows the widget. */
        fun launcherHasPicture(): Boolean?

        /** What is drawn into the picture: this build, the language, the 12/24-hour clock, and [units]. */
        fun pictureKey(units: RegionalUnits): String

        suspend fun publishedKey(): String?

        suspend fun savePublishedKey(key: String)

        /** Publishes the picture; `false` where the launcher refused it or it failed. */
        suspend fun publish(): Boolean

        /** Keeps the job that holds the picture waiting; see [TrailStatsWidgetPreviews]. */
        fun holdPicture()
    }
}

/**
 * The job that holds the Trail Stats widget's picker picture: always waiting, so WorkManager never
 * turns a component off and Android never drops the picture for it, and once a day a check that
 * puts the picture back if the launcher lost it anyway.
 */
@HiltWorker
class TrailStatsPictureWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val previews: TrailStatsWidgetPreviews
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        previews.refresh()
        return Result.success()
    }
}

/** [TrailStatsWidgetPreviews.PicturePublisher] for the real launcher, noting what it published in a small file. */
internal class GlancePicturePublisher @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : TrailStatsWidgetPreviews.PicturePublisher {
    // Device-bound, like the picture it describes: kept out of backups and transfers.
    private val keyFile = File(context.noBackupFilesDir, KEY_FILE_NAME)

    private val receivers = listOf(TrailStatsWidgetReceiver::class, TrailGlanceWidgetReceiver::class)

    override fun launcherHasPicture(): Boolean? = runCatching {
        AppWidgetManager.getInstance(context)
            .getInstalledProvidersForPackage(context.packageName, null)
            .filter { provider -> receivers.any { it.java.name == provider.provider.className } }
            .takeIf { it.isNotEmpty() }
            ?.let { installed ->
                installed.size == receivers.size &&
                    installed.all {
                        it.generatedPreviewCategories and AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN != 0
                    }
            }
    }.getOrNull()

    override fun pictureKey(units: RegionalUnits): String {
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        }.getOrDefault(0L)
        return listOf(
            version.toString(),
            context.resources.configuration.locales.toLanguageTags(),
            units.distance.name,
            units.temperature.name,
            if (DateFormat.is24HourFormat(context)) "24h" else "12h"
        )
            .joinToString(separator = "|")
    }

    override suspend fun publishedKey(): String? = withContext(ioDispatcher) {
        runCatching { keyFile.takeIf(File::exists)?.readText() }.getOrNull()
    }

    override suspend fun savePublishedKey(key: String) = withContext(ioDispatcher) {
        runCatching { keyFile.writeText(key) }
        Unit
    }

    override suspend fun publish(): Boolean = receivers.map { publish(it) }.all { it }

    private suspend fun publish(receiver: KClass<out GlanceAppWidgetReceiver>): Boolean = try {
        GlanceAppWidgetManager(context).setWidgetPreviews(receiver) ==
            GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    override fun holdPicture() {
        runCatching {
            val request = PeriodicWorkRequestBuilder<TrailStatsPictureWorker>(1, TimeUnit.DAYS).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(HOLD_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }

    private companion object {
        const val KEY_FILE_NAME = "trail_stats_widget_picture"
        const val HOLD_WORK_NAME = "openhikes_widget_picture_hold"
    }
}

/** Binds [GlancePicturePublisher]; outside [WidgetModule], so the test widget module leaves it in place. */
@Module
@InstallIn(SingletonComponent::class)
internal interface WidgetPictureModule {
    @Binds
    fun bindPicturePublisher(impl: GlancePicturePublisher): TrailStatsWidgetPreviews.PicturePublisher
}
