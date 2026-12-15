package app.openhikes.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.openhikes.R
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.UserSettings
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import dagger.hilt.android.AndroidEntryPoint
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Reconfigurable Glance widget settings activity letting hikers either follow whichever trail is
 * selected in OpenHikes or pin a specific hike from their library to an individual widget instance.
 */
@AndroidEntryPoint
class TrailWidgetConfigActivity : ComponentActivity() {
    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var userSettingsRepository: UserSettingsRepository

    @Inject
    lateinit var widgetSnapshotStore: WidgetSnapshotStore

    @Inject
    lateinit var clock: OpenHikesClock

    @Inject
    lateinit var snapshotCoordinator: TrailWidgetSnapshotCoordinator

    @Inject
    @DefaultDispatcher
    lateinit var defaultDispatcher: CoroutineDispatcher

    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var currentPinnedHikeId by mutableStateOf<HikeId?>(null)
    private var isSaving by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        appWidgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        loadCurrentPinnedSelection()
        enableEdgeToEdge()
        setContent {
            val hikes by hikeRepository.hikes.collectAsStateWithLifecycle(initialValue = emptyList())
            val settingsFlow = remember(userSettingsRepository) {
                userSettingsRepository.userSettings.catch { error ->
                    if (error is IOException) emit(UserSettings()) else throw error
                }
            }
            val settings by settingsFlow.collectAsStateWithLifecycle(initialValue = UserSettings())
            val finishedHikes = hikes.filterNot { it.isRecording }

            OpenHikesTheme {
                TrailWidgetConfigScreen(
                    state = TrailWidgetConfigUiState(
                        hikes = finishedHikes,
                        distanceUnit = settings.distanceUnit,
                        pinnedHikeId = currentPinnedHikeId,
                        isSaving = isSaving
                    ),
                    onSelectFollowSelected = { applySelection(null) },
                    onSelectHike = { hikeId -> applySelection(hikeId) },
                    onClose = ::finish
                )
            }
        }
    }

    private fun loadCurrentPinnedSelection() {
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
        lifecycleScope.launch {
            runCatching {
                val glanceId = GlanceAppWidgetManager(this@TrailWidgetConfigActivity).getGlanceIdBy(appWidgetId)
                val prefs = getAppWidgetState(
                    this@TrailWidgetConfigActivity,
                    PreferencesGlanceStateDefinition,
                    glanceId
                )
                prefs[TrailGlanceWidget.PINNED_HIKE_ID_KEY]?.takeIf(String::isNotBlank)?.let(::HikeId)
            }.onSuccess { pinned ->
                currentPinnedHikeId = pinned
            }
        }
    }

    private fun applySelection(pinnedHikeId: HikeId?) {
        if (isSaving) return
        isSaving = true
        currentPinnedHikeId = pinnedHikeId
        lifecycleScope.launch {
            try {
                if (pinnedHikeId != null) {
                    withContext(NonCancellable + defaultDispatcher) {
                        val hike = hikeRepository.observeHike(pinnedHikeId).first()
                        if (hike != null) {
                            val snapshot = SharedTrailSnapshot.fromHike(
                                hike = hike,
                                updatedAtEpochMillis = clock.nowEpochMillis()
                            )
                            widgetSnapshotStore.savePinnedTrail(snapshot)
                        }
                    }
                }
                if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    runCatching {
                        val glanceId = GlanceAppWidgetManager(this@TrailWidgetConfigActivity).getGlanceIdBy(appWidgetId)
                        updateAppWidgetState(this@TrailWidgetConfigActivity, glanceId) { prefs ->
                            if (pinnedHikeId != null) {
                                prefs[TrailGlanceWidget.PINNED_HIKE_ID_KEY] = pinnedHikeId.value
                            } else {
                                prefs.remove(TrailGlanceWidget.PINNED_HIKE_ID_KEY)
                            }
                        }
                        TrailGlanceWidget().update(this@TrailWidgetConfigActivity, glanceId)
                    }
                    snapshotCoordinator.onInstalledWidgetsChanged()
                    setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
                } else {
                    setResult(RESULT_OK)
                }
                finish()
            } finally {
                isSaving = false
            }
        }
    }
}

@Immutable
internal data class TrailWidgetConfigUiState(
    val hikes: List<HikeSummary> = emptyList(),
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val pinnedHikeId: HikeId? = null,
    val isSaving: Boolean = false
)

@Composable
internal fun TrailWidgetConfigScreen(
    state: TrailWidgetConfigUiState,
    onSelectFollowSelected: () -> Unit,
    onSelectHike: (HikeId) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .testTag(OpenHikesTestTags.WIDGET_CONFIG_SCREEN),
        topBar = {
            WidgetConfigTopBar(onClose = onClose)
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = SCREEN_PADDING_DP.dp, vertical = SECTION_GAP_DP.dp),
            verticalArrangement = Arrangement.spacedBy(SECTION_GAP_DP.dp)
        ) {
            item(key = "selected_trail") {
                WidgetOptionCard {
                    WidgetConfigOptionRow(
                        title = stringResource(R.string.trail_widget_config_selected_title),
                        subtitle = stringResource(R.string.trail_widget_config_selected_summary),
                        selected = state.pinnedHikeId == null,
                        enabled = !state.isSaving,
                        onClick = onSelectFollowSelected,
                        testTag = OpenHikesTestTags.WIDGET_CONFIG_SELECTED_TRAIL
                    )
                }
            }
            if (state.hikes.isNotEmpty()) {
                item(key = "pin_heading") {
                    Text(
                        text = stringResource(R.string.trail_widget_config_pin_heading),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(start = ROW_HORIZONTAL_PADDING_DP.dp)
                            .semantics { heading() }
                    )
                }
                item(key = "hikes_card") {
                    WidgetConfigHikeListCard(
                        hikes = state.hikes,
                        distanceUnit = state.distanceUnit,
                        pinnedHikeId = state.pinnedHikeId,
                        isSaving = state.isSaving,
                        onSelectHike = onSelectHike
                    )
                }
            }
        }
    }
}

@Composable
private fun WidgetConfigHikeListCard(
    hikes: List<HikeSummary>,
    distanceUnit: DistanceUnit,
    pinnedHikeId: HikeId?,
    isSaving: Boolean,
    onSelectHike: (HikeId) -> Unit
) {
    WidgetOptionCard {
        hikes.forEachIndexed { index, hike ->
            if (index > 0) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.padding(horizontal = ROW_HORIZONTAL_PADDING_DP.dp)
                )
            }
            WidgetConfigOptionRow(
                title = hike.displayTitle,
                subtitle = HikeMetricsFormatter.formatDistance(hike.distanceMeters, distanceUnit),
                selected = pinnedHikeId == hike.id,
                enabled = !isSaving,
                onClick = { onSelectHike(hike.id) },
                testTag = OpenHikesTestTags.widgetConfigHikeOption(hike.id.value)
            )
        }
    }
}

@Composable
private fun WidgetConfigTopBar(onClose: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SCREEN_PADDING_DP.dp, vertical = TOP_BAR_VERTICAL_DP.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = stringResource(R.string.trail_widget_config_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        IconButton(
            onClick = onClose,
            modifier = Modifier.defaultMinSize(minWidth = TOUCH_TARGET_DP.dp, minHeight = TOUCH_TARGET_DP.dp)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Close),
                contentDescription = stringResource(R.string.trail_widget_config_close_description)
            )
        }
    }
}

@Composable
private fun WidgetOptionCard(content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(CARD_RADIUS_DP.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            content()
        }
    }
}

@Composable
private fun WidgetConfigOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = ROW_MIN_HEIGHT_DP.dp)
            .testTag(testTag)
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = ROW_HORIZONTAL_PADDING_DP.dp, vertical = ROW_VERTICAL_PADDING_DP.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (selected) {
            Spacer(modifier = Modifier.size(CHECK_GAP_DP.dp))
            Icon(
                painter = painterResource(OpenHikesIcons.Check),
                contentDescription = stringResource(R.string.trail_widget_config_selected_badge),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(CHECK_ICON_DP.dp)
            )
        }
    }
}

private const val SCREEN_PADDING_DP = 16
private const val TOP_BAR_VERTICAL_DP = 12
private const val SECTION_GAP_DP = 16
private const val CARD_RADIUS_DP = 24
private const val ROW_MIN_HEIGHT_DP = 56
private const val ROW_HORIZONTAL_PADDING_DP = 16
private const val ROW_VERTICAL_PADDING_DP = 12
private const val TOUCH_TARGET_DP = 48
private const val CHECK_GAP_DP = 12
private const val CHECK_ICON_DP = 20
