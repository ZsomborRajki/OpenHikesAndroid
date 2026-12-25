package app.openhikes.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.openhikes.R
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.unavailability
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.UserSettings
import app.openhikes.core.ui.components.LibraryUnavailableNotice
import app.openhikes.core.ui.components.announced
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import dagger.hilt.android.AndroidEntryPoint
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Reconfigurable Glance widget settings activity letting hikers either follow whichever trail is
 * selected in OpenHikes or pin a specific hike from their library to an individual widget instance.
 *
 * It reports `RESULT_OK` only once [TrailWidgetConfigurator] has applied the choice. When a step
 * fails, the screen stays open on the widget’s previous choice with an error the hiker can retry.
 */
@AndroidEntryPoint
class TrailWidgetConfigActivity : ComponentActivity() {
    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var userSettingsRepository: UserSettingsRepository

    @Inject
    lateinit var configurator: TrailWidgetConfigurator

    @Inject
    lateinit var snapshotCoordinator: TrailWidgetSnapshotCoordinator

    @Inject
    lateinit var libraryStorage: LibraryStorage

    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var currentPinnedHikeId by mutableStateOf<HikeId?>(null)
    private var isSaving by mutableStateOf(false)
    private var saveFailed by mutableStateOf(false)
    private var saveFailureCount by mutableIntStateOf(0)
    private var lastChoice by mutableStateOf<HikeId?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        appWidgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        // The window's title is what TalkBack announces as the screen opens and what Recents
        // shows, so it names the widget being set up, as the heading does.
        val titleRes = titleFor(appWidgetId)
        setTitle(titleRes)
        loadCurrentPinnedSelection()
        enableEdgeToEdge()
        setContent {
            val hikes by hikeRepository.hikes.collectAsStateWithLifecycle(initialValue = emptyList())
            val unavailability = remember(libraryStorage) { libraryStorage.unavailability() }
            val isLibraryUnavailable by unavailability.collectAsStateWithLifecycle(initialValue = false)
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
                        // The row tapped is marked at once, and unmarked again if it could not be applied.
                        pinnedHikeId = if (isSaving) lastChoice else currentPinnedHikeId,
                        isSaving = isSaving,
                        saveFailed = saveFailed,
                        saveFailureCount = saveFailureCount,
                        titleRes = titleRes,
                        isLibraryUnavailable = isLibraryUnavailable
                    ),
                    onSelectFollowSelected = { applySelection(null) },
                    onSelectHike = { hikeId -> applySelection(hikeId) },
                    onRetry = { applySelection(lastChoice) },
                    onClose = ::finish,
                    // Its own root beside the map's, so UiAutomator journeys see its tags too.
                    modifier = Modifier.semantics { testTagsAsResourceId = true }
                )
            }
        }
    }

    /** The Trail and the Trail Stats widgets share this screen; it is titled for the one being set up. */
    @StringRes
    private fun titleFor(appWidgetId: Int): Int {
        val provider = AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)?.provider
        return if (provider?.className == TrailStatsWidgetReceiver::class.java.name) {
            R.string.trail_stats_widget_name
        } else {
            R.string.trail_widget_config_title
        }
    }

    private fun loadCurrentPinnedSelection() {
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
        lifecycleScope.launch {
            currentPinnedHikeId = configurator.pinnedHikeId(appWidgetId)
        }
    }

    private fun applySelection(pinnedHikeId: HikeId?) {
        if (isSaving) return
        isSaving = true
        saveFailed = false
        lastChoice = pinnedHikeId
        lifecycleScope.launch {
            // A choice half applied when the Activity goes away still finishes or rolls back.
            val applied = try {
                withContext(NonCancellable) { configurator.apply(appWidgetId, pinnedHikeId) }
            } finally {
                isSaving = false
            }
            if (applied) currentPinnedHikeId = pinnedHikeId
            // Pins are read again whatever the outcome, in case a rollback could not put one back.
            if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) snapshotCoordinator.onInstalledWidgetsChanged()
            if (!applied) {
                saveFailed = true
                saveFailureCount++
                return@launch
            }
            if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
            } else {
                setResult(RESULT_OK)
            }
            finish()
        }
    }
}

@Immutable
internal data class TrailWidgetConfigUiState(
    val hikes: List<HikeSummary> = emptyList(),
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val pinnedHikeId: HikeId? = null,
    val isSaving: Boolean = false,
    val saveFailed: Boolean = false,
    /** How many choices could not be applied: tells the same error twice apart. */
    val saveFailureCount: Int = 0,
    @StringRes val titleRes: Int = R.string.trail_widget_config_title,
    /** This launch could not open the saved hikes, so there is none to pin for now. */
    val isLibraryUnavailable: Boolean = false
)

@Composable
internal fun TrailWidgetConfigScreen(
    state: TrailWidgetConfigUiState,
    onSelectFollowSelected: () -> Unit,
    onSelectHike: (HikeId) -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .testTag(OpenHikesTestTags.WIDGET_CONFIG_SCREEN),
        topBar = {
            Column {
                WidgetConfigTopBar(title = stringResource(state.titleRes), onClose = onClose)
                // Above the list rather than in it, so the error shows however far the hiker scrolled.
                if (state.saveFailed) {
                    WidgetConfigSaveError(failureCount = state.saveFailureCount, onRetry = onRetry)
                }
            }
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
            if (state.isLibraryUnavailable) {
                item(key = "library_unavailable") { LibraryUnavailableNotice() }
            }
            if (state.hikes.isNotEmpty()) {
                item(key = "pin_heading") { WidgetConfigPinHeading() }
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
private fun WidgetConfigPinHeading() {
    Text(
        text = stringResource(R.string.trail_widget_config_pin_heading),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(start = ROW_HORIZONTAL_PADDING_DP.dp)
            .semantics { heading() }
    )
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
private fun WidgetConfigTopBar(title: String, onClose: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SCREEN_PADDING_DP.dp, vertical = TOP_BAR_VERTICAL_DP.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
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
private fun WidgetConfigSaveError(failureCount: Int, onRetry: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(CARD_RADIUS_DP.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SCREEN_PADDING_DP.dp)
    ) {
        Column(
            modifier = Modifier.padding(
                start = ROW_HORIZONTAL_PADDING_DP.dp,
                end = ERROR_BUTTON_END_PADDING_DP.dp,
                top = ROW_VERTICAL_PADDING_DP.dp
            )
        ) {
            Text(
                text = stringResource(R.string.trail_widget_config_save_error),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier
                    .announced(occurrence = failureCount)
                    .testTag(OpenHikesTestTags.WIDGET_CONFIG_SAVE_ERROR)
            )
            TextButton(
                onClick = onRetry,
                modifier = Modifier
                    .align(Alignment.End)
                    .defaultMinSize(minWidth = TOUCH_TARGET_DP.dp, minHeight = TOUCH_TARGET_DP.dp)
                    .testTag(OpenHikesTestTags.WIDGET_CONFIG_TRY_AGAIN)
            ) {
                Text(
                    text = stringResource(R.string.trail_widget_config_try_again),
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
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

/**
 * A radio button that can be tapped while it is the chosen one too: setup opens on what the widget
 * shows now, and tapping that finishes it. So it is not `selectable`, which leaves a chosen radio
 * button without the click that TalkBack and Switch Access look for.
 */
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
            .toggleable(value = selected, enabled = enabled, role = Role.RadioButton, onValueChange = { onClick() })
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
                contentDescription = null,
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
private const val ERROR_BUTTON_END_PADDING_DP = 4
