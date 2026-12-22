package app.openhikes.core.ui.permission

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

private const val MAXIMUM_QUESTIONS = 3

/**
 * Asks Android for precise location once for each [request] (see [PreciseLocationRequests]), and
 * answers at once when it is already allowed. That the question went up is remembered over a
 * rotation, a fold or a resize, and over the end of the process: Android takes one question at a
 * time, and gives a second one an empty answer.
 *
 * An empty answer is no refusal. It also comes when another part of the app is asking something, or
 * when Android closed its dialog because the app was opened from its icon. The grant itself decides:
 * allowed by now, the tap goes on; if not, the question comes back the next time the app is in
 * front, up to [MAXIMUM_QUESTIONS] times in case a phone withdraws it every time. It comes back only
 * while its screen is still open, never on a later return to it.
 */
@Composable
fun PreciseLocationRequestEffect(request: String?, onAnswered: (grantedFine: Boolean, grantedCoarse: Boolean) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnAnswered by rememberUpdatedState(onAnswered)
    var askedFor by rememberSaveable { mutableStateOf<String?>(null) }
    // Not keyed to the request: a restored screen can be given the answer before it knows the request.
    var questions by remember { mutableIntStateOf(0) }
    var asksAgain by remember { mutableStateOf(false) }
    val answer = {
        asksAgain = false
        currentOnAnswered(
            context.holds(Manifest.permission.ACCESS_FINE_LOCATION),
            context.holds(Manifest.permission.ACCESS_COARSE_LOCATION)
        )
    }
    val question = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { answers ->
        val isWithdrawn = answers.isEmpty() && !context.holds(Manifest.permission.ACCESS_FINE_LOCATION)
        if (isWithdrawn && questions < MAXIMUM_QUESTIONS) asksAgain = true else answer()
    }

    LaunchedEffect(request, lifecycleOwner) {
        if (request == null) return@LaunchedEffect
        // In front, as Android 16 wants an app that starts a location foreground service to be.
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (askedFor == request && !asksAgain) return@repeatOnLifecycle
            if (askedFor != request) questions = 0
            askedFor = request
            asksAgain = false
            if (context.holds(Manifest.permission.ACCESS_FINE_LOCATION)) {
                answer()
            } else {
                questions += 1
                question.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                )
            }
        }
    }
}

private fun Context.holds(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
