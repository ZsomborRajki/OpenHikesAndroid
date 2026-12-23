package app.openhikes.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import app.openhikes.core.designsystem.theme.mapSheetSurface
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.ui.navigation.FullWindowRoute
import app.openhikes.core.ui.navigation.OfflineMapsRoute
import app.openhikes.core.ui.navigation.SettingsCategoryRoute
import app.openhikes.core.ui.navigation.SettingsRoute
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
    LeaveForMapOnBack(isEnabled = leadsToMap, leaving = leaving, onBack = onBack)
}

/**
 * Moves [leaving] with the back gesture and answers it.
 *
 * It is an overlay handler, which is asked before the navigation display's own. Between two of one
 * priority the one added last is asked, and once the activity was made anew with Settings open that
 * was the display's: it drew the home sheet's list into this window.
 */
@Composable
private fun LeaveForMapOnBack(isEnabled: Boolean, leaving: Animatable<Float, AnimationVector1D>, onBack: () -> Unit) {
    val dispatcher = checkNotNull(LocalNavigationEventDispatcherOwner.current).navigationEventDispatcher
    val scope = rememberCoroutineScope()
    val settleSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val currentOnBack by rememberUpdatedState(onBack)
    val handler = remember(scope, leaving, settleSpec) {
        LeaveForMapHandler(
            onProgress = { progress -> scope.launch { leaving.snapTo(progress) } },
            onCancelled = { scope.launch { leaving.animateTo(0f, settleSpec) } },
            onCompleted = { currentOnBack() }
        )
    }
    SideEffect { handler.isBackEnabled = isEnabled }
    DisposableEffect(dispatcher, handler) {
        dispatcher.addHandler(handler, NavigationEventDispatcher.PRIORITY_OVERLAY)
        onDispose(handler::remove)
    }
}

private class LeaveForMapHandler(
    private val onProgress: (Float) -> Unit,
    private val onCancelled: () -> Unit,
    private val onCompleted: () -> Unit
) : NavigationEventHandler<NavigationEventInfo>(NavigationEventInfo.None, isBackEnabled = false) {
    override fun onBackProgressed(event: NavigationEvent) = onProgress(event.progress)

    override fun onBackCancelled() = onCancelled()

    override fun onBackCompleted() = onCompleted()
}

/**
 * Dims the map and what floats on it while Settings is open in the side panel, and keeps every touch
 * from them. As in Google Maps, a tap on it does nothing: Settings closes with its own button or Back.
 *
 * The status bar has one colour of icons for the panel and the map, and it is the panel's. Where the
 * map of [mapStyleId] is dark beside a light panel, or light beside a dark one, the panel's surface
 * goes on over the map behind the status bar, so that the clock and the battery both read.
 */
@Composable
internal fun SettingsMapScrim(isVisible: Boolean, mapStyleId: String) {
    val isSystemDark = isSystemInDarkTheme()
    AnimatedVisibility(visible = isVisible, enter = fadeIn(), exit = fadeOut()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = MAP_SCRIM_ALPHA))
                .pointerInput(Unit) {}
        ) {
            if (MapStyleCatalog.style(mapStyleId).chrome.resolveDarkTheme(isSystemDark) != isSystemDark) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsTopHeight(WindowInsets.statusBars)
                        .background(MaterialTheme.colorScheme.mapSheetSurface)
                )
            }
        }
    }
}
