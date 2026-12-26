package app.openhikes.widget

import android.content.Context
import android.content.Intent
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
import androidx.glance.appwidget.PreviewSizeMode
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
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.location.RecordingWidgetSync
import app.openhikes.core.location.TrailWalkWidgetSync
import app.openhikes.core.location.WallClockChange
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.model.TrailWidgetEntry
import app.openhikes.core.model.TrailWidgetMetricKind
import app.openhikes.core.model.TrailWidgetPolicy
import app.openhikes.core.model.TrailWidgetSizeClass
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.widgetPosition
import app.openhikes.core.ui.format.FormattedTrailWidgetMetric
import app.openhikes.core.ui.format.ResourceFormatterWords
import app.openhikes.core.ui.format.TrailWidgetFooter
import app.openhikes.core.ui.format.TrailWidgetFormatter
import app.openhikes.core.ui.format.is24HourClock
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Jetpack Glance Home Screen widget displaying the selected (or pinned) trail's rendered shape,
 * weather temperature and climb — or the live active recording whenever one is underway.
 *
 * Laid out as the iOS app's Trail widget: the map keeps the middle, the temperature and the figures
 * stand on the top line, and the shape of the climb stands on the bottom edge
 * ([TrailRibbonRenderer]). A line of words stands over it only while something is happening
 * ([TrailWidgetFooter]): what is left of a walk and when it arrives, or a recording's running clock.
 * The trail's name is not drawn, and TalkBack says it.
 *
 * Recording always outranks trail following (active or paused, pinned or unconfigured) so the
 * Home Screen, Live Update notification, Quick Settings tile, and Map Activity Capsule never
 * disagree about which outing is active.
 *
 * The sizes are exact rather than responsive, as the Trail Stats widget's are: the map and the
 * ribbon are bitmaps drawn to the widget's real size, and [TrailWidgetFoot] measures the bottom line
 * against its real width. The provider lets it be placed as small as 110 by 110 dp.
 */
class TrailGlanceWidget : GlanceAppWidget() {
    override val stateDefinition = PreferencesGlanceStateDefinition

    override val sizeMode: SizeMode = SizeMode.Exact

    override val previewSizeMode: PreviewSizeMode =
        SizeMode.Responsive(setOf(DpSize(300.dp, 155.dp), DpSize(300.dp, 300.dp)))

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val units = context.widgetPreviewUnits()
        provideContent {
            GlanceTheme {
                TrailGlanceWidgetContent(
                    entry = TrailWidgetPreviewData.followedTrailEntry(),
                    units = units,
                    is24Hour = context.is24HourClock(),
                    elapsedRealtimeMillis = 0L
                )
            }
        }
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideTrailWidgetSession(context, id) { trailDrawing(it.trailWidgetMaps()) }
    }

    /** [elapsedRealtimeMillis] is what the device's own clock read at the entry's date. */
    internal data class LoadedWidgetData(
        val entry: TrailWidgetEntry,
        val units: RegionalUnits,
        val elapsedRealtimeMillis: Long
    )

    internal data class WidgetLoadKey(val pinnedHikeId: HikeId?, val snapshotVersion: Long, val refreshTick: Long)

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface TrailWidgetEntryPoint {
        fun widgetSnapshotStore(): WidgetSnapshotStore
        fun snapshotCoordinator(): TrailWidgetSnapshotCoordinator
        fun widgetRefreshSignal(): WidgetRefreshSignal
        fun widgetRedrawScheduler(): TrailWidgetRedrawScheduler
        fun trailStatsWidgetPreviews(): TrailStatsWidgetPreviews
        fun trailWidgetMaps(): TrailWidgetMaps
        fun recordingWidgetSync(): RecordingWidgetSync
        fun wallClockChange(): WallClockChange
        fun userSettingsRepository(): UserSettingsRepository
        fun clock(): OpenHikesClock

        @IoDispatcher
        fun ioDispatcher(): CoroutineDispatcher
    }

    companion object {
        val PINNED_HIKE_ID_KEY = stringPreferencesKey("pinned_hike_id")

        internal suspend fun loadWidgetData(
            pinnedHikeId: HikeId?,
            snapshotStore: WidgetSnapshotStore,
            settingsRepository: UserSettingsRepository,
            clock: OpenHikesClock,
            ioDispatcher: CoroutineDispatcher,
            walkSync: TrailWalkWidgetSync? = null
        ): LoadedWidgetData = withContext(ioDispatcher) {
            val selectedTrail = snapshotStore.loadSelectedTrail()
            val pinnedTrail = pinnedHikeId?.let { snapshotStore.loadPinnedTrail(it) }
            val recording = snapshotStore.loadRecording()
            val weather = snapshotStore.loadWeather()
            val units = runCatching { settingsRepository.userSettings.first().units }
                .recoverCatching { error ->
                    if (error is IOException) RegionalUnits() else throw error
                }
                .getOrDefault(RegionalUnits())
            val now = clock.mark()
            val resolved = TrailWidgetPolicy.resolve(
                nowEpochMillis = now.wallEpochMillis,
                selectedTrail = selectedTrail,
                pinnedHikeId = pinnedHikeId,
                pinnedTrail = pinnedTrail,
                recording = recording,
                weather = weather
            )
            val trail = resolved.trail
            val current = if (trail == null) null else walkSync?.forRedraw(trail, now.wallEpochMillis)
            val entry = if (current == null || current === trail) resolved else resolved.copy(trail = current)
            LoadedWidgetData(entry = entry, units = units, elapsedRealtimeMillis = now.elapsedRealtimeMillis)
        }
    }
}

/**
 * What a trail widget draws for one entry: the entry the shared policy resolved, the hiker's
 * regional units, whether Android shows clock times on a
 * 24-hour clock, read again at every redraw, and the device's elapsed realtime at the entry's date,
 * which a clock the launcher ticks is counted from.
 */
internal typealias TrailWidgetDrawing = @Composable (
    entry: TrailWidgetEntry,
    units: RegionalUnits,
    is24Hour: Boolean,
    elapsedRealtimeMillis: Long
) -> Unit

/** How a placed Trail widget is drawn in its live session. */
internal fun trailDrawing(maps: TrailWidgetMaps? = null): TrailWidgetDrawing = { entry, units, is24Hour, elapsed ->
    TrailGlanceWidgetContent(
        entry = entry,
        units = units,
        is24Hour = is24Hour,
        elapsedRealtimeMillis = elapsed,
        maps = maps
    )
}

/**
 * Runs one placed trail widget's live session: loads its pin and the entry the shared policy
 * resolves, then redraws [content] whenever the pin, a snapshot, the refresh signal or the regional
 * units change. The Trail and the Trail Stats widgets both run this, so they show the same subject,
 * and both ask [TrailWidgetRedrawScheduler] to draw them again when what they show next changes by
 * itself.
 */
internal suspend fun GlanceAppWidget.provideTrailWidgetSession(
    context: Context,
    id: GlanceId,
    content: (TrailGlanceWidget.TrailWidgetEntryPoint) -> TrailWidgetDrawing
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
        walkSync = entryPoint.snapshotCoordinator().trailWalkWidgetSync,
        pinnedHikeId = initialPinnedHikeId,
        snapshotStore = snapshotStore,
        settingsRepository = settingsRepository,
        clock = clock,
        ioDispatcher = ioDispatcher
    )

    // Constructing the map renderer can open the local tile catalog on a cold widget start.
    val drawing = withContext(ioDispatcher) { content(entryPoint) }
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
            walkSync = entryPoint.snapshotCoordinator().trailWalkWidgetSync,
            scheduleRedraw = { atEpochMillis ->
                if (appWidgetId != null) redrawScheduler.scheduleRedraw(appWidgetId, atEpochMillis)
            },
            content = drawing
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
    walkSync: TrailWalkWidgetSync? = null,
    scheduleRedraw: (atEpochMillis: Long) -> Unit = {},
    content: TrailWidgetDrawing = trailDrawing()
) {
    val prefs = currentState<Preferences>()
    val pinnedHikeId = prefs[TrailGlanceWidget.PINNED_HIKE_ID_KEY]?.takeIf(String::isNotBlank)?.let(::HikeId)
    val snapshotVersion by snapshotStore.snapshotVersion.collectAsState()
    val refreshTick by refreshSignal.tick.collectAsState()
    val unitsFlow = remember(settingsRepository) {
        settingsRepository.userSettings
            .catch { error -> if (error is IOException) emit(UserSettings()) else throw error }
            .map { it.units }
            .distinctUntilChanged()
    }
    val units by unitsFlow.collectAsState(initial = initialLoaded.units)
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
                walkSync = walkSync,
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

    // Read on every redraw the refresh signal asks for, so the 12/24-hour switch is drawn at once.
    val is24Hour = LocalContext.current.is24HourClock()

    GlanceTheme {
        content(loaded.entry, units, is24Hour, loaded.elapsedRealtimeMillis)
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
    units: RegionalUnits,
    is24Hour: Boolean,
    elapsedRealtimeMillis: Long,
    modifier: GlanceModifier = GlanceModifier,
    maps: TrailWidgetMaps? = null
) {
    val context = LocalContext.current
    val words = ResourceFormatterWords(context)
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
            maps = maps,
            snapshot = recording,
            footer = TrailWidgetFooter.ofRecording(
                snapshot = recording,
                shown = sizeClass.metricLimit,
                unit = units.distance,
                words = words,
                is24Hour = is24Hour
            ),
            clockOffsetMillis = elapsedRealtimeMillis - entry.dateEpochMillis,
            weather = entry.weather,
            units = units,
            size = size,
            sizeClass = sizeClass,
            modifier = rootModifier
        )
        trail != null -> TrailGlanceContent(
            maps = maps,
            snapshot = trail,
            footer = TrailWidgetFooter.ofTrail(
                snapshot = trail,
                nowEpochMillis = entry.dateEpochMillis,
                unit = units.distance,
                words = words,
                is24Hour = is24Hour
            ),
            weather = entry.weather,
            units = units,
            size = size,
            sizeClass = sizeClass,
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
    maps: TrailWidgetMaps?,
    snapshot: SharedRecordingSnapshot,
    footer: TrailWidgetFooter,
    clockOffsetMillis: Long,
    weather: SharedWeatherReading?,
    units: RegionalUnits,
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    modifier: GlanceModifier = GlanceModifier
) {
    val words = ResourceFormatterWords(LocalContext.current)
    val metrics = TrailWidgetFormatter.formatMetrics(
        candidates = TrailWidgetPolicy.recordingMetrics(snapshot, limit = sizeClass.metricLimit),
        unit = units.distance,
        words = words
    )
    val spoken = TrailWidgetFormatter.recordingAccessibilityDescription(
        snapshot = snapshot,
        metrics = metrics,
        weather = weather,
        units = units,
        words = words,
        footer = footer
    )
    val plainFoot = glanceFoot(size, sizeClass, footer)
    val map = rememberTrailWidgetMap(maps, size, plainFoot, recording = snapshot)
    val foot = map?.foot ?: plainFoot
    val headerWeather = weather.takeIf { foot.showsTemperature }
    Box(modifier = modifier.semantics { contentDescription = spoken }) {
        GlanceTrailMap(
            map = map,
            size = size,
            foot = foot,
            tint = TrailWidgetBitmapRenderer.RECORDING_TINT_ARGB,
            recording = snapshot
        )
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(
                    start = sizeClass.paddingDp.dp,
                    top = sizeClass.paddingDp.dp,
                    end = sizeClass.paddingDp.dp,
                    bottom = foot.bottomPaddingDp.dp
                )
        ) {
            WidgetHeaderRow(
                metrics = foot.headerChips(metrics, headerWeather, units.temperature, hasIndicator = true),
                leading = {
                    RecordingHeaderLeading(
                        isCapturingFixes = snapshot.isCapturingFixes,
                        weather = headerWeather,
                        units = units
                    )
                }
            )
            Spacer(modifier = GlanceModifier.defaultWeight())
            GlanceFooterLine(footer = footer, foot = foot, clockOffsetMillis = clockOffsetMillis)
        }
    }
}

@Composable
private fun RecordingHeaderLeading(isCapturingFixes: Boolean, weather: SharedWeatherReading?, units: RegionalUnits) {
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
            modifier = GlanceModifier.size(HEADER_INDICATOR_DP.dp)
        )
        if (weather != null) {
            Spacer(modifier = GlanceModifier.width(HEADER_GAP_DP.dp))
            Text(
                text = TrailWidgetFormatter.temperatureNarrow(weather, units.temperature),
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = HEADER_TEMPERATURE_SP.sp,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun TrailGlanceContent(
    maps: TrailWidgetMaps?,
    snapshot: SharedTrailSnapshot,
    footer: TrailWidgetFooter?,
    weather: SharedWeatherReading?,
    units: RegionalUnits,
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    modifier: GlanceModifier = GlanceModifier
) {
    val words = ResourceFormatterWords(LocalContext.current)
    val metrics = TrailWidgetFormatter.formatMetrics(
        candidates = TrailWidgetPolicy.trailMetrics(snapshot, limit = sizeClass.metricLimit),
        unit = units.distance,
        words = words
    )
    val spoken = TrailWidgetFormatter.trailAccessibilityDescription(
        snapshot = snapshot,
        metrics = metrics,
        weather = weather,
        units = units,
        words = words,
        footer = footer
    )
    val tintColor = TrailWidgetBitmapRenderer.parseTintHex(snapshot.tintHex)
    val plainFoot = glanceFoot(size, sizeClass, footer, snapshot)
    val map = rememberTrailWidgetMap(maps, size, plainFoot, trail = snapshot)
    val foot = map?.foot ?: plainFoot
    val headerWeather = weather.takeIf { foot.showsTemperature }
    Box(modifier = modifier.semantics { contentDescription = spoken }) {
        GlanceTrailMap(size, foot, tintColor, map, trail = snapshot)
        GlanceRibbon(snapshot = snapshot, tintColor = tintColor, foot = foot)
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(
                    start = sizeClass.paddingDp.dp,
                    top = sizeClass.paddingDp.dp,
                    end = sizeClass.paddingDp.dp,
                    bottom = foot.bottomPaddingDp.dp
                )
        ) {
            WidgetHeaderRow(
                metrics = foot.headerChips(metrics, headerWeather, units.temperature),
                leading = { GlanceWeatherLabel(weather = headerWeather, units = units) }
            )
            Spacer(modifier = GlanceModifier.defaultWeight())
            if (footer != null) GlanceFooterLine(footer = footer, foot = foot)
            GlanceProgressBar(
                snapshot = snapshot,
                tintColor = tintColor,
                foot = foot,
                isUnderWords = footer != null
            )
        }
    }
}

@Composable
private fun GlanceWeatherLabel(weather: SharedWeatherReading?, units: RegionalUnits) {
    if (weather != null) {
        Text(
            text = TrailWidgetFormatter.temperatureNarrow(weather, units.temperature),
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontSize = HEADER_TEMPERATURE_SP.sp,
                fontWeight = FontWeight.Medium
            ),
            maxLines = 1
        )
    }
}

/** The picture and line travel to the launcher as one bounded bitmap. */
@Composable
private fun GlanceTrailMap(
    size: DpSize,
    foot: TrailWidgetFoot,
    tint: Int,
    map: TrailWidgetMap?,
    trail: SharedTrailSnapshot? = null,
    recording: SharedRecordingSnapshot? = null
) {
    val pixels = TrailWidgetPixels.map(
        size.width.value,
        size.height.value,
        LocalContext.current.resources.displayMetrics.density
    )
    val density = pixels.density
    val line = TrailWidgetBitmapRenderer.renderTrailBitmap(
        polyline = trail?.polyline ?: requireNotNull(recording).polyline,
        pauseIndices = trail?.pauseIndices ?: requireNotNull(recording).pauseIndices,
        liveFix = trail?.liveFix?.coordinate ?: recording?.polyline?.lastOrNull(),
        tintColorArgb = tint,
        lineWidthPx = foot.sizeClass.routeLineWidthDp * density,
        widthPx = pixels.widthPx,
        heightPx = pixels.heightPx,
        insetPx = (foot.sizeClass.paddingDp + TrailWidgetFoot.LINE_EXTRA_INSET_DP) * density,
        insetTopPx = foot.lineTopInsetDp * density,
        insetBottomPx = foot.lineBottomInsetDp * density,
        markEnds = trail != null,
        position = trail?.widgetPosition,
        map = map
    )
    Image(
        provider = ImageProvider(line),
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier = GlanceModifier.fillMaxSize()
    )
    if (map != null) GlanceMapCredit(map)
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
                            modifier = GlanceModifier.size(TrailWidgetFoot.GLYPH_DP.dp)
                        )
                        Spacer(modifier = GlanceModifier.width(TrailWidgetFoot.GLYPH_GAP_DP.dp))
                        Text(
                            text = metric.value,
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = TrailWidgetFoot.TRAILING_SP.sp,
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

internal const val WIDGET_CORNER_RADIUS_DP = 24
private const val EMPTY_PADDING_DP = 10
private const val EMPTY_ICON_DP = 24
private const val EMPTY_GAP_DP = 4
private const val EMPTY_FONT_SP = 11
