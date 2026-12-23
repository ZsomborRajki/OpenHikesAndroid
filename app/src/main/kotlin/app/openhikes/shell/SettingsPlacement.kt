package app.openhikes.shell

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.openhikes.core.designsystem.theme.mapSheetSurface
import app.openhikes.core.ui.navigation.FullWindowRoute
import app.openhikes.core.ui.navigation.OfflineMapsRoute
import app.openhikes.core.ui.navigation.SettingsCategoryRoute
import app.openhikes.core.ui.navigation.SettingsRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val WindowTopPadding = 8.dp
private val LeavingCornerRadius = 28.dp
private const val LEAVING_SCALE = 0.9f
private const val MAP_SCRIM_ALPHA = 0.32f

/**
 * Whether this route is Settings, one of its pages, or Offline Maps opened from there. None of them
 * is about the map, so they are shown where Google Maps shows its own: over the whole window on a
 * phone held upright ([SettingsWindow]), and where there is a side panel, in it at the window's full
 * height, with the map beside it dimmed ([SettingsMapScrim]).
 */
internal val Any?.isSettingsPage: Boolean
    get() = when (this) {
        SettingsRoute, is SettingsCategoryRoute -> true
        is OfflineMapsRoute -> !overMap
        else -> false
    }

/** Whether this route takes the whole window in [shellLayout], instead of the sheet or side panel. */
internal fun Any?.fillsWindow(shellLayout: ShellLayout): Boolean =
    this is FullWindowRoute || (shellLayout == ShellLayout.BOTTOM_SHEET && isSettingsPage)

/**
 * The whole window given to Settings on the compact layout, on the sheet's own surface.
 *
 * [leadsToMap] is whether Back leaves Settings rather than one of its pages. The page then shrinks
 * away from the map as the back gesture goes on. The navigation display cannot show that step
 * itself: it only knows the screens in the window, and beneath this one is the sheet.
 */
@Composable
internal fun SettingsWindow(leadsToMap: Boolean, onBack: () -> Unit, content: @Composable () -> Unit) {
    val leaving = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val settleSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    Surface(
        color = MaterialTheme.colorScheme.mapSheetSurface,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val scale = lerp(1f, LEAVING_SCALE, leaving.value)
                scaleX = scale
                scaleY = scale
                shape = RoundedCornerShape(LeavingCornerRadius * leaving.value.coerceIn(0f, 1f))
                clip = leaving.value > 0f
            }
    ) {
        Box(modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(top = WindowTopPadding)) { content() }
    }
    PredictiveBackHandler(enabled = leadsToMap) { progress ->
        try {
            progress.collect { event -> leaving.snapTo(event.progress) }
            onBack()
        } catch (cancelled: CancellationException) {
            scope.launch { leaving.animateTo(0f, settleSpec) }
            throw cancelled
        }
    }
}

/**
 * Dims the map and what floats on it while Settings is open in the side panel, and keeps every touch
 * from them. As in Google Maps, a tap on it does nothing: Settings closes with its own button or Back.
 */
@Composable
internal fun SettingsMapScrim(isVisible: Boolean) {
    AnimatedVisibility(visible = isVisible, enter = fadeIn(), exit = fadeOut()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = MAP_SCRIM_ALPHA))
                .pointerInput(Unit) {}
        )
    }
}
