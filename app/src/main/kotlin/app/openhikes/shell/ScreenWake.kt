package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.UserSettings
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Whether *Keep the Screen On* asks for the display now: a recording or a followed trail is under
 * way. A paused one is too, since a hiker who stopped to find the way is the one reading the map. A
 * recording that never ran, such as a start that was refused, is not.
 */
internal fun screenOnWhileUnderWay(
    settings: Flow<UserSettings>,
    recording: Flow<RecordingSessionState>,
    walk: Flow<TrailWalkSessionState>
): Flow<Boolean> = combine(
    settings.catch { if (it is IOException) emit(UserSettings()) else throw it }.map { it.keepScreenAwake },
    recording.map { it.holdsRecording && it.hasRun },
    walk.map { it.isWalkActive }
) { isEnabled, isRecording, isWalking -> isEnabled && (isRecording || isWalking) }.distinctUntilChanged()

/**
 * Keeps the display on over every screen while [isHeld] says so and the app is on screen. The one
 * place that does, and a leaf of its own so that the shell around it does not run for it.
 */
@Composable
internal fun KeepScreenOnEffect(isHeld: Flow<Boolean>) {
    val view = LocalView.current
    val holds by isHeld.collectAsStateWithLifecycle(initialValue = false)
    LifecycleStartEffect(view, holds) {
        view.keepScreenOn = holds
        onStopOrDispose { view.keepScreenOn = false }
    }
}
