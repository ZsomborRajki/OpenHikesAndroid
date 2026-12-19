package app.openhikes.widget

import android.content.Context
import android.content.Intent
import android.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.openhikes.MainActivity
import app.openhikes.R
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.location.RecordingWidgetSync
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.model.TrailWidgetEntry
import app.openhikes.core.model.TrailWidgetMetricKind
import app.openhikes.core.model.TrailWidgetPolicy
import app.openhikes.core.model.TrailWidgetSizeClass
import app.openhikes.core.ui.format.FormattedTrailWidgetMetric
import app.openhikes.core.ui.format.ResourceFormatterWords
import app.openhikes.core.ui.format.TrailWidgetFormatter
import app.openhikes.core.ui.format.is24HourClock
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Jetpack Glance Home Screen widget displaying the selected (or pinned) trail's rendered shape,
 * progress, and weather temperature — or the live active recording whenever one is underway.
 *
 * Recording always outranks trail following (active or paused, pinned or unconfigured) so the
 * Home Screen, Live Update notification, Quick Settings tile, and Map Activity Capsule never
 * disagree about which outing is active.
 */
class TrailGlanceWidget : GlanceAppWidget() {
    override val stateDefinition = PreferencesGlanceStateDefinition

    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(COMPACT_SIZE, MEDIUM_SIZE, LARGE_SIZE)
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideTrailWidgetSession(context, id) { entry, distanceUnit, isDarkTheme, _ ->
            TrailGlanceWidgetContent(entry = entry, distanceUnit = distanceUnit, isDarkTheme = isDarkTheme)
        }
    }

    internal data class LoadedWidgetData(val entry: TrailWidgetEntry, val distanceUnit: DistanceUnit)

    internal data class WidgetLoadKey(val pinnedHikeId: HikeId?, val snapshotVersion: Long, val refreshTick: Long)

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface TrailWidgetEntryPoint {
        fun widgetSnapshotStore(): WidgetSnapshotStore
        fun snapshotCoordinator(): TrailWidgetSnapshotCoordinator
        fun widgetRefreshSignal(): WidgetRefreshSignal
        fun widgetRedrawScheduler(): TrailWidgetRedrawScheduler
        fun widgetUpdateDispatcher(): WidgetUpdateDispatcher
        fun trailStatsWidgetPreviews(): TrailStatsWidgetPreviews
        fun recordingWidgetSync(): RecordingWidgetSync
        fun userSettingsRepository(): UserSettingsRepository
        fun clock(): OpenHikesClock

        @IoDispatcher
        fun ioDispatcher(): CoroutineDispatcher
    }

    companion object {
        val PINNED_HIKE_ID_KEY = stringPreferencesKey("pinned_hike_id")
        val COMPACT_SIZE = DpSize(155.dp, 155.dp)
        val MEDIUM_SIZE = DpSize(300.dp, 155.dp)
        val LARGE_SIZE = DpSize(300.dp, 300.dp)

        internal suspend fun loadWidgetData(
            pinnedHikeId: HikeId?,
            snapshotStore: WidgetSnapshotStore,
            settingsRepository: UserSettingsRepository,
            clock: OpenHikesClock,
            ioDispatcher: CoroutineDispatcher
        ): LoadedWidgetData = withContext(ioDispatcher) {
            val selectedTrail = snapshotStore.loadSelectedTrail()
            val pinnedTrail = pinnedHikeId?.let { snapshotStore.loadPinnedTrail(it) }
            val recording = snapshotStore.loadRecording()
            val weather = snapshotStore.loadWeather()
            val unit = runCatching { settingsRepository.userSettings.first().distanceUnit }
                .recoverCatching { error ->
                    if (error is IOException) DistanceUnit.METRIC else throw error
                }
                .getOrDefault(DistanceUnit.METRIC)
            val entry = TrailWidgetPolicy.resolve(
                nowEpochMillis = clock.nowEpochMillis(),
                selectedTrail = selectedTrail,
                pinnedHikeId = pinnedHikeId,
                pinnedTrail = pinnedTrail,
                recording = recording,
                weather = weather
            )
            LoadedWidgetData(entry = entry, distanceUnit = unit)
        }
    }
}

/**
 * What a trail widget draws for one entry: the entry the shared policy resolved, the hiker's
 * distance unit, whether the launcher is in a dark theme, and whether Android shows clock times on
 * a 24-hour clock, read again at every redraw.
 */
internal typealias TrailWidgetDrawing = @Composable (
    entry: TrailWidgetEntry,
    distanceUnit: DistanceUnit,
    isDarkTheme: Boolean,
    is24Hour: Boolean
) -> Unit

/**
 * Runs one placed trail widget's live session: loads its pin and the entry the shared policy
 * resolves, then redraws [content] whenever the pin, a snapshot, the refresh signal or the distance
 * unit changes. The Trail and the Trail Stats widgets both run this, so they show the same subject,
 * and both ask [TrailWidgetRedrawScheduler] to draw them again when what they show next changes by
 * itself.
 */
internal suspend fun GlanceAppWidget.provideTrailWidgetSession(
    context: Context,
    id: GlanceId,
    content: TrailWidgetDrawing
): Nothing {
    val entryPoint = EntryPointAccessors.fromApplication(
        context.applicationContext,
        TrailGlanceWidget.TrailWidgetEntryPoint::class.java
    )
    val snapshotStore = entryPoint.widgetSnapshotStore()
    val refreshSignal = entryPoint.widgetRefreshSignal()
    val settingsRepository = entryPoint.userSettingsRepository()
    val clock = entryPoint.clock()
    val ioDispatcher = entryPoint.ioDispatcher()
    val redrawScheduler = entryPoint.widgetRedrawScheduler()
    val appWidgetId = runCatching { GlanceAppWidgetManager(context).getAppWidgetId(id) }.getOrNull()

    val initialPrefs: Preferences = runCatching {
        getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
    }.getOrNull() ?: androidx.datastore.preferences.core.emptyPreferences()
    val initialPinnedHikeId =
        initialPrefs[TrailGlanceWidget.PINNED_HIKE_ID_KEY]?.takeIf(String::isNotBlank)?.let(::HikeId)
    // A recording's figures are written by the minute only while a trail widget is placed: one
    // placed since is drawn first from the latest.
    entryPoint.recordingWidgetSync().catchUpForWidget()
    val initialSnapshotVersion = snapshotStore.snapshotVersion.value
    val initialRefreshTick = refreshSignal.tick.value
    val initialLoaded = TrailGlanceWidget.loadWidgetData(
        pinnedHikeId = initialPinnedHikeId,
        snapshotStore = snapshotStore,
        settingsRepository = settingsRepository,
        clock = clock,
        ioDispatcher = ioDispatcher
    )

    provideContent {
        TrailGlanceLiveSession(
            initialKey = TrailGlanceWidget.WidgetLoadKey(
                pinnedHikeId = initialPinnedHikeId,
                snapshotVersion = initialSnapshotVersion,
                refreshTick = initialRefreshTick
            ),
            initialLoaded = initialLoaded,
            snapshotStore = snapshotStore,
            refreshSignal = refreshSignal,
            settingsRepository = settingsRepository,
            clock = clock,
            ioDispatcher = ioDispatcher,
            scheduleRedraw = { atEpochMillis ->
                if (appWidgetId != null) redrawScheduler.scheduleRedraw(appWidgetId, atEpochMillis)
            },
            content = content
        )
    }
}

@Suppress("LongParameterList")
@Composable
internal fun TrailGlanceLiveSession(
    initialKey: TrailGlanceWidget.WidgetLoadKey,
    initialLoaded: TrailGlanceWidget.LoadedWidgetData,
    snapshotStore: WidgetSnapshotStore,
    refreshSignal: WidgetRefreshSignal,
    settingsRepository: UserSettingsRepository,
    clock: OpenHikesClock,
    ioDispatcher: CoroutineDispatcher,
    scheduleRedraw: (atEpochMillis: Long) -> Unit = {},
    content: TrailWidgetDrawing = { entry, distanceUnit, isDarkTheme, _ ->
        TrailGlanceWidgetContent(entry = entry, distanceUnit = distanceUnit, isDarkTheme = isDarkTheme)
    }
) {
    val prefs = currentState<Preferences>()
    val pinnedHikeId = prefs[TrailGlanceWidget.PINNED_HIKE_ID_KEY]?.takeIf(String::isNotBlank)?.let(::HikeId)
    val snapshotVersion by snapshotStore.snapshotVersion.collectAsState()
    val refreshTick by refreshSignal.tick.collectAsState()
    val distanceUnitFlow = remember(settingsRepository) {
        settingsRepository.userSettings
            .catch { error -> if (error is IOException) emit(app.openhikes.core.model.UserSettings()) else throw error }
            .map { it.distanceUnit }
            .distinctUntilChanged()
    }
    val distanceUnit by distanceUnitFlow.collectAsState(initial = initialLoaded.distanceUnit)
    var loaded by remember { mutableStateOf(initialLoaded) }
    var lastLoadedKey by remember { mutableStateOf(initialKey) }
    val currentKey = TrailGlanceWidget.WidgetLoadKey(
        pinnedHikeId = pinnedHikeId,
        snapshotVersion = snapshotVersion,
        refreshTick = refreshTick
    )

    LaunchedEffect(currentKey) {
        if (currentKey != lastLoadedKey) {
            loaded = TrailGlanceWidget.loadWidgetData(
                pinnedHikeId = currentKey.pinnedHikeId,
                snapshotStore = snapshotStore,
                settingsRepository = settingsRepository,
                clock = clock,
                ioDispatcher = ioDispatcher
            )
            lastLoadedKey = currentKey
        }
    }

    // What is drawn changes by itself at a moment the entry knows: draw it again then.
    LaunchedEffect(loaded.entry) {
        scheduleRedraw(loaded.entry.nextRefreshAtEpochMillis())
    }

    val isDarkTheme = LocalContext.current.isNightMode()
    // Read on every redraw the refresh signal asks for, so the 12/24-hour switch is drawn at once.
    val is24Hour = LocalContext.current.is24HourClock()

    GlanceTheme {
        content(loaded.entry, distanceUnit, isDarkTheme, is24Hour)
    }
}

/**
 * BroadcastReceiver registering [TrailGlanceWidget] with Android's AppWidgetManager.
 */
class TrailGlanceWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TrailGlanceWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        onTrailWidgetsDeleted(context, appWidgetIds)
    }
}

@Composable
internal fun TrailGlanceWidgetContent(
    entry: TrailWidgetEntry,
    distanceUnit: DistanceUnit,
    isDarkTheme: Boolean,
    modifier: GlanceModifier = GlanceModifier
) {
    val context = LocalContext.current
    val size = LocalSize.current
    val sizeClass = TrailWidgetSizeClass.fromDimensionsDp(size.width.value, size.height.value)
    val launchIntent = buildWidgetLaunchIntent(context, entry.deepLink)

    val rootModifier = modifier
        .fillMaxSize()
        .appWidgetBackground()
        .background(GlanceTheme.colors.widgetBackground)
        .cornerRadius(WIDGET_CORNER_RADIUS_DP.dp)
        .clickable(actionStartActivity(launchIntent))

    val recording = entry.recording
    val trail = entry.trail
    when {
        recording != null -> RecordingGlanceContent(
            snapshot = recording,
            weather = entry.weather,
            distanceUnit = distanceUnit,
            size = size,
            sizeClass = sizeClass,
            isDarkTheme = isDarkTheme,
            modifier = rootModifier
        )
        trail != null -> TrailGlanceContent(
            snapshot = trail,
            weather = entry.weather,
            distanceUnit = distanceUnit,
            size = size,
            sizeClass = sizeClass,
            isDarkTheme = isDarkTheme,
            modifier = rootModifier
        )
        else -> EmptyGlanceContent(
            isPinnedMissing = entry.isPinnedMissing,
            modifier = rootModifier
        )
    }
}

@Composable
private fun RecordingGlanceContent(
    snapshot: SharedRecordingSnapshot,
    weather: SharedWeatherReading?,
    distanceUnit: DistanceUnit,
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    isDarkTheme: Boolean,
    modifier: GlanceModifier = GlanceModifier
) {
    val words = ResourceFormatterWords(LocalContext.current)
    val metrics = TrailWidgetFormatter.formatMetrics(
        candidates = TrailWidgetPolicy.recordingMetrics(snapshot, limit = sizeClass.metricLimit),
        unit = distanceUnit,
        words = words
    )
    val spoken = TrailWidgetFormatter.recordingAccessibilityDescription(
        snapshot = snapshot,
        metrics = metrics,
        weather = weather,
        unit = distanceUnit,
        words = words
    )
    val density = LocalContext.current.resources.displayMetrics.density
    val traceBitmap = TrailWidgetBitmapRenderer.renderTrailBitmap(
        polyline = snapshot.polyline,
        pauseIndices = snapshot.pauseIndices,
        liveFix = snapshot.polyline.lastOrNull(),
        tintColorArgb = TrailWidgetBitmapRenderer.RECORDING_TINT_ARGB,
        lineWidthPx = sizeClass.routeLineWidthDp * density,
        widthPx = (size.width.value * density).roundToInt(),
        heightPx = (size.height.value * density).roundToInt(),
        insetPx = (sizeClass.paddingDp + CANVAS_EXTRA_INSET_DP) * density,
        isDarkTheme = isDarkTheme
    )

    Box(modifier = modifier.semantics { contentDescription = spoken }) {
        Image(
            provider = ImageProvider(traceBitmap),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = GlanceModifier.fillMaxSize()
        )
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(sizeClass.paddingDp.dp)
        ) {
            WidgetHeaderRow(
                metrics = metrics,
                leading = {
                    RecordingHeaderLeading(
                        isCapturingFixes = snapshot.isCapturingFixes,
                        weather = weather,
                        distanceUnit = distanceUnit
                    )
                }
            )
            Spacer(modifier = GlanceModifier.defaultWeight())
        }
    }
}

@Composable
private fun RecordingHeaderLeading(
    isCapturingFixes: Boolean,
    weather: SharedWeatherReading?,
    distanceUnit: DistanceUnit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val indicatorIcon = if (isCapturingFixes) OpenHikesIcons.Record else OpenHikesIcons.Pause
        val indicatorTint = if (isCapturingFixes) {
            ColorProvider(androidx.compose.ui.graphics.Color(TrailWidgetBitmapRenderer.RECORDING_TINT_ARGB))
        } else {
            GlanceTheme.colors.onSurfaceVariant
        }
        Image(
            provider = ImageProvider(indicatorIcon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(indicatorTint),
            modifier = GlanceModifier.size(INDICATOR_ICON_DP.dp)
        )
        if (weather != null) {
            Spacer(modifier = GlanceModifier.width(HEADER_GAP_DP.dp))
            Text(
                text = TrailWidgetFormatter.temperatureNarrow(weather, distanceUnit),
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = TEMP_FONT_SP.sp,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun TrailGlanceContent(
    snapshot: SharedTrailSnapshot,
    weather: SharedWeatherReading?,
    distanceUnit: DistanceUnit,
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    isDarkTheme: Boolean,
    modifier: GlanceModifier = GlanceModifier
) {
    val words = ResourceFormatterWords(LocalContext.current)
    val metrics = TrailWidgetFormatter.formatMetrics(
        candidates = TrailWidgetPolicy.trailMetrics(snapshot, limit = sizeClass.metricLimit),
        unit = distanceUnit,
        words = words
    )
    val spoken = TrailWidgetFormatter.trailAccessibilityDescription(
        snapshot = snapshot,
        metrics = metrics,
        weather = weather,
        unit = distanceUnit,
        words = words
    )
    val density = LocalContext.current.resources.displayMetrics.density
    val tintColor = TrailWidgetBitmapRenderer.parseTintHex(snapshot.tintHex)
    val trailBitmap = renderTrailWidgetBitmap(
        polyline = snapshot.polyline,
        pauseIndices = snapshot.pauseIndices,
        liveFix = snapshot.liveFix?.coordinate,
        tintColorArgb = tintColor,
        size = size,
        sizeClass = sizeClass,
        density = density,
        isDarkTheme = isDarkTheme
    )

    Box(modifier = modifier.semantics { contentDescription = spoken }) {
        Image(
            provider = ImageProvider(trailBitmap),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = GlanceModifier.fillMaxSize()
        )
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(sizeClass.paddingDp.dp)
        ) {
            WidgetHeaderRow(
                metrics = metrics,
                leading = { GlanceWeatherLabel(weather = weather, distanceUnit = distanceUnit) }
            )
            Spacer(modifier = GlanceModifier.defaultWeight())
            TrailGlanceFooter(
                snapshot = snapshot,
                size = size,
                sizeClass = sizeClass,
                tintColor = tintColor,
                isDarkTheme = isDarkTheme
            )
        }
    }
}

@Composable
private fun GlanceWeatherLabel(weather: SharedWeatherReading?, distanceUnit: DistanceUnit) {
    if (weather != null) {
        Text(
            text = TrailWidgetFormatter.temperatureNarrow(weather, distanceUnit),
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontSize = TEMP_FONT_SP.sp,
                fontWeight = FontWeight.Medium
            ),
            maxLines = 1
        )
    }
}

@Suppress("LongParameterList")
private fun renderTrailWidgetBitmap(
    polyline: List<app.openhikes.core.model.GeoCoordinate>,
    pauseIndices: List<Int>,
    liveFix: app.openhikes.core.model.GeoCoordinate?,
    tintColorArgb: Int,
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    density: Float,
    isDarkTheme: Boolean
): android.graphics.Bitmap = TrailWidgetBitmapRenderer.renderTrailBitmap(
    polyline = polyline,
    pauseIndices = pauseIndices,
    liveFix = liveFix,
    tintColorArgb = tintColorArgb,
    lineWidthPx = sizeClass.routeLineWidthDp * density,
    widthPx = (size.width.value * density).roundToInt(),
    heightPx = (size.height.value * density).roundToInt(),
    insetPx = (sizeClass.paddingDp + CANVAS_EXTRA_INSET_DP) * density,
    isDarkTheme = isDarkTheme
)

@Composable
private fun TrailGlanceFooter(
    snapshot: SharedTrailSnapshot,
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    tintColor: Int,
    isDarkTheme: Boolean
) {
    if (sizeClass != TrailWidgetSizeClass.COMPACT && snapshot.title.isNotBlank()) {
        Text(
            text = snapshot.title,
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontSize = TITLE_FONT_SP.sp,
                fontWeight = FontWeight.Medium
            ),
            maxLines = 1
        )
        if (snapshot.progressFraction != null) {
            Spacer(modifier = GlanceModifier.height(PROGRESS_TITLE_GAP_DP.dp))
        }
    }
    val progressFraction = snapshot.progressFraction ?: return
    val density = LocalContext.current.resources.displayMetrics.density
    val barBitmap = TrailWidgetBitmapRenderer.renderProgressBarBitmap(
        fraction = progressFraction,
        tintColorArgb = tintColor,
        trackColorArgb = if (isDarkTheme) TRACK_DARK_ARGB else TRACK_LIGHT_ARGB,
        widthPx = ((size.width.value - sizeClass.paddingDp * 2) * density).roundToInt(),
        heightPx = (PROGRESS_HEIGHT_DP * density).roundToInt()
    )
    Image(
        provider = ImageProvider(barBitmap),
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier = GlanceModifier
            .fillMaxWidth()
            .height(PROGRESS_HEIGHT_DP.dp)
    )
}

@Composable
private fun WidgetHeaderRow(metrics: List<FormattedTrailWidgetMetric>, leading: @Composable () -> Unit) {
    Row(
        modifier = GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        leading()
        Spacer(modifier = GlanceModifier.defaultWeight())
        if (metrics.isNotEmpty()) {
            Column(horizontalAlignment = Alignment.End) {
                metrics.forEach { metric ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            provider = ImageProvider(iconForMetric(metric.kind)),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
                            modifier = GlanceModifier.size(METRIC_ICON_DP.dp)
                        )
                        Spacer(modifier = GlanceModifier.width(METRIC_ICON_GAP_DP.dp))
                        Text(
                            text = metric.value,
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = METRIC_FONT_SP.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun EmptyGlanceContent(isPinnedMissing: Boolean, modifier: GlanceModifier = GlanceModifier) {
    val context = LocalContext.current
    val message = if (isPinnedMissing) {
        context.getString(R.string.trail_widget_pinned_missing)
    } else {
        context.getString(R.string.trail_widget_empty_prompt)
    }
    Column(
        modifier = modifier
            .padding(EMPTY_PADDING_DP.dp)
            .semantics { contentDescription = message },
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Image(
            provider = ImageProvider(OpenHikesIcons.Hiking),
            contentDescription = null,
            colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
            modifier = GlanceModifier.size(EMPTY_ICON_DP.dp)
        )
        Spacer(modifier = GlanceModifier.height(EMPTY_GAP_DP.dp))
        Text(
            text = message,
            style = TextStyle(
                color = GlanceTheme.colors.onSurfaceVariant,
                fontSize = EMPTY_FONT_SP.sp,
                textAlign = TextAlign.Center
            ),
            maxLines = 4
        )
    }
}

internal fun iconForMetric(kind: TrailWidgetMetricKind): Int = when (kind) {
    TrailWidgetMetricKind.ASCENT,
    TrailWidgetMetricKind.ASCENT_LEFT -> OpenHikesIcons.TrendingUp
    TrailWidgetMetricKind.DESCENT -> OpenHikesIcons.TrendingDown
    TrailWidgetMetricKind.LENGTH -> OpenHikesIcons.Route
    TrailWidgetMetricKind.DISTANCE -> OpenHikesIcons.DirectionsWalk
    TrailWidgetMetricKind.CURRENT_ELEVATION -> OpenHikesIcons.Hiking
    TrailWidgetMetricKind.AVERAGE_SPEED -> OpenHikesIcons.Speed
    TrailWidgetMetricKind.ELAPSED -> OpenHikesIcons.Schedule
    TrailWidgetMetricKind.HIGH_POINT -> OpenHikesIcons.ArrowUpward
    TrailWidgetMetricKind.LOW_POINT -> OpenHikesIcons.ArrowDownward
    TrailWidgetMetricKind.POINTS -> OpenHikesIcons.Place
}

/**
 * Glance clears the removed widgets' state; the coordinator drops the pins no widget uses any
 * more, and their waiting redraws are cancelled.
 */
internal fun onTrailWidgetsDeleted(context: Context, appWidgetIds: IntArray) {
    val entryPoint = EntryPointAccessors.fromApplication(
        context.applicationContext,
        TrailGlanceWidget.TrailWidgetEntryPoint::class.java
    )
    entryPoint.widgetRedrawScheduler().cancel(appWidgetIds)
    entryPoint.snapshotCoordinator().onInstalledWidgetsChanged()
}

internal fun buildWidgetLaunchIntent(context: Context, destination: TrailWidgetDeepLink.Destination?): Intent =
    Intent(context, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val uriString = destination?.let(TrailWidgetDeepLink::uriFor)
        if (uriString != null) {
            putExtra(EXTRA_WIDGET_DEEP_LINK, uriString)
        }
    }

const val EXTRA_WIDGET_DEEP_LINK = "app.openhikes.widget.extra.DEEP_LINK"

private const val WIDGET_CORNER_RADIUS_DP = 24
private const val CANVAS_EXTRA_INSET_DP = 16
private const val INDICATOR_ICON_DP = 12
private const val HEADER_GAP_DP = 5
private const val TEMP_FONT_SP = 12
private const val TITLE_FONT_SP = 12
private const val METRIC_ICON_DP = 11
private const val METRIC_ICON_GAP_DP = 3
private const val METRIC_FONT_SP = 11
private const val PROGRESS_TITLE_GAP_DP = 4
private const val PROGRESS_HEIGHT_DP = 3
private const val EMPTY_PADDING_DP = 10
private const val EMPTY_ICON_DP = 24
private const val EMPTY_GAP_DP = 4
private const val EMPTY_FONT_SP = 11
private val TRACK_LIGHT_ARGB = Color.argb(72, 0, 0, 0)
private val TRACK_DARK_ARGB = Color.argb(96, 255, 255, 255)
