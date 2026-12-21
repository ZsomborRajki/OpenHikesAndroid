package app.openhikes.core.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.components.SheetContextActions

/**
 * Only the detail entry named by the back stack may supply actions, even while Nav3 composes both
 * sides of a transition. The entry owns the callbacks and withdraws them when it leaves composition.
 */
@Stable
class HikeDetailMapActions(private val topHikeId: HikeId?) {
    private var source by mutableStateOf<State<SheetContextActions>?>(null)

    val actions: SheetContextActions?
        get() = source?.value

    @Composable
    fun Publish(hikeId: HikeId, actions: SheetContextActions) {
        if (hikeId != topHikeId) return
        val current = rememberUpdatedState(actions)
        DisposableEffect(this) {
            source = current
            onDispose { if (source === current) source = null }
        }
    }
}
