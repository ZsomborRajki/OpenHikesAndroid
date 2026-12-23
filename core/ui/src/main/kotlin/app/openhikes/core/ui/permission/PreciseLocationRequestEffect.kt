package app.openhikes.core.ui.permission

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withStateAtLeast
import kotlinx.coroutines.launch

/**
 * Asks Android for precise location once for each tap in [requests], and answers at once when it is
 * already allowed. Android takes one question at a time, and gives a second one an empty answer.
 *
 * An empty answer is no refusal. It also comes when another part of the app is asking something, or
 * when Android closed its dialog because the app was opened from its icon. The grant itself decides:
 * allowed by now, the tap goes on; if not, the question comes back the next time the app is in
 * front, for as long as [requests] still waits for it.
 *
 * It waits until its screen is in front, with one exception: a tap handed over from the screen before
 * that has nothing to ask waits only for the app to be. Its screen is not in front while it is still
 * coming in, and going straight Back would take it away, and the tap with it, before it ever was.
 */
@Composable
fun PreciseLocationRequestEffect(
    requests: PreciseLocationRequests,
    onAnswered: (grantedFine: Boolean, grantedCoarse: Boolean) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val appLifecycleOwner = LocalActivity.current as? LifecycleOwner ?: lifecycleOwner
    val currentOnAnswered by rememberUpdatedState(onAnswered)
    val request by requests.request.collectAsStateWithLifecycle()
    val answer = {
        currentOnAnswered(
            context.holds(Manifest.permission.ACCESS_FINE_LOCATION),
            context.holds(Manifest.permission.ACCESS_COARSE_LOCATION)
        )
    }
    val question = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { answers ->
        val isWithdrawn = answers.isEmpty() && !context.holds(Manifest.permission.ACCESS_FINE_LOCATION)
        if (!isWithdrawn || !requests.takeBackQuestion()) answer()
    }

    LaunchedEffect(requests, request, lifecycleOwner, appLifecycleOwner) {
        if (request == null) return@LaunchedEffect
        if (requests.takeHandedOver() && context.holds(Manifest.permission.ACCESS_FINE_LOCATION)) {
            launch {
                // In front, as Android 16 wants an app that starts a location foreground service to be.
                appLifecycleOwner.withStateAtLeast(Lifecycle.State.RESUMED) {
                    if (requests.isQuestionDue) answer()
                }
            }
        }
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!requests.isQuestionDue) return@repeatOnLifecycle
            if (context.holds(Manifest.permission.ACCESS_FINE_LOCATION)) {
                answer()
            } else if (requests.takeQuestion()) {
                question.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                )
            }
        }
    }
}

private fun Context.holds(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
