package app.openhikes.widget

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.TileService
import androidx.glance.appwidget.updateAll
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.TrailWidgetPins
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.quicksettings.HikeRecordingTileService
import dagger.Binds
import dagger.Module
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * In-process monotonic refresh signal observed inside active [TrailGlanceWidget] and
 * [TrailStatsGlanceWidget] sessions so
 * time-based refreshes (such as 3-hour weather expiry) and explicit update triggers re-evaluate
 * widget policy even while Jetpack Glance reuses an existing session without rerunning `provideGlance`.
 */
@Singleton
class WidgetRefreshSignal @Inject constructor() {
    private val tickState = MutableStateFlow(0L)

    val tick: StateFlow<Long> = tickState.asStateFlow()

    fun bump() {
        tickState.update { it + 1L }
    }
}

/**
 * Production [WidgetUpdateDispatcher] driving Jetpack Glance updates, Quick Settings tile
 * listening requests, and WorkManager weather-expiry redraws.
 */
@Singleton
internal class GlanceWidgetUpdateDispatcher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val snapshotStore: WidgetSnapshotStore,
    private val refreshSignal: WidgetRefreshSignal,
    private val clock: OpenHikesClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) : WidgetUpdateDispatcher {
    override fun requestTrailWidgetUpdate() {
        refreshSignal.bump()
        applicationScope.launch(ioDispatcher) {
            updateEveryTrailWidget(context)
        }
    }

    override suspend fun requestTrailWidgetUpdateUnlessRecording(): Boolean {
        if (snapshotStore.loadRecording() != null) return false
        requestTrailWidgetUpdate()
        return true
    }

    override fun requestQuickSettingsTileUpdate() {
        runCatching {
            TileService.requestListeningState(
                context,
                ComponentName(context, HikeRecordingTileService::class.java)
            )
        }
    }

    override fun scheduleWeatherExpiryRefresh(expiresAtEpochMillis: Long) {
        val delayMillis = (expiresAtEpochMillis - clock.nowEpochMillis()).coerceAtLeast(MINIMUM_EXPIRY_DELAY_MILLIS)
        runCatching {
            val request = OneTimeWorkRequestBuilder<TrailWidgetExpiryWorker>()
                .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                WEATHER_EXPIRY_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }

    override fun cancelWeatherExpiryRefresh() {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(WEATHER_EXPIRY_WORK_NAME)
        }
    }

    private companion object {
        const val WEATHER_EXPIRY_WORK_NAME = "openhikes_widget_weather_expiry"
        const val MINIMUM_EXPIRY_DELAY_MILLIS = 1_000L
    }
}

/**
 * One-shot WorkManager worker scheduled at a weather reading's 3-hour expiry boundary so placed
 * home screen widgets drop stale temperatures on time, including inside active Glance sessions.
 */
@HiltWorker
class TrailWidgetExpiryWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val refreshSignal: WidgetRefreshSignal
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        refreshSignal.bump()
        updateEveryTrailWidget(applicationContext)
        return Result.success()
    }
}

/**
 * Redraws every placed Trail and Trail Stats widget. They show one subject between them, so a
 * change to it redraws both, and one that fails to redraw does not keep the other from it.
 */
internal suspend fun updateEveryTrailWidget(context: Context) {
    runCatching { TrailGlanceWidget().updateAll(context) }
    runCatching { TrailStatsGlanceWidget().updateAll(context) }
}

/**
 * Production Hilt bindings for home screen widget state and Quick Settings tile updates.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class WidgetModule {
    @Binds
    @Singleton
    internal abstract fun bindWidgetUpdateDispatcher(impl: GlanceWidgetUpdateDispatcher): WidgetUpdateDispatcher

    @Binds
    internal abstract fun bindInstalledTrailWidgetPins(impl: GlanceInstalledTrailWidgetPins): InstalledTrailWidgetPins

    @Binds
    @Singleton
    internal abstract fun bindTrailWidgetPins(impl: GlanceTrailWidgetPins): TrailWidgetPins
}
