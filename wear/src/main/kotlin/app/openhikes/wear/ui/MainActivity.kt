package app.openhikes.wear.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.AppScaffold
import dagger.hilt.android.AndroidEntryPoint

/**
 * The watch app's single activity, holding a small stack of screens: home, the phone's hike, a
 * kept trail, and the trail being followed. Back (the swipe from the edge) pops one.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private var openRequest by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openRequest = screenRequested(intent)
        setContent {
            OpenHikesWatchTheme {
                AppScaffold {
                    WatchApp(openRequest = openRequest, onOpenHandled = { openRequest = null })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        screenRequested(intent)?.let { openRequest = it }
    }

    private fun screenRequested(intent: Intent?): String? = when {
        intent == null -> null
        intent.getBooleanExtra(EXTRA_OPEN_FOLLOW, false) -> FOLLOW
        intent.getBooleanExtra(EXTRA_OPEN_PHONE, false) -> PHONE
        else -> null
    }

    companion object {
        /** Set by the follow's ongoing activity, to open the trail being followed. */
        const val EXTRA_OPEN_FOLLOW = "app.openhikes.wear.OPEN_FOLLOW"

        /** Set by the tile and the recording's ongoing activity, to open the phone's hike. */
        const val EXTRA_OPEN_PHONE = "app.openhikes.wear.OPEN_PHONE"
    }
}

private const val HOME = "home"
private const val PHONE = "phone"
private const val FOLLOW = "follow"
private const val TRAIL_PREFIX = "trail:"

@Composable
private fun WatchApp(openRequest: String?, onOpenHandled: () -> Unit, viewModel: TrailsViewModel = hiltViewModel()) {
    var stack by rememberSaveable { mutableStateOf(listOf(HOME)) }
    val shelf by viewModel.shelf.collectAsStateWithLifecycle()
    val following by viewModel.following.collectAsStateWithLifecycle()
    val phone by viewModel.phone.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onShown() }
    NotificationPermissionRequest()
    LaunchedEffect(openRequest) {
        if (openRequest != null) {
            stack = listOf(HOME, openRequest)
            onOpenHandled()
        }
    }
    BackHandler(enabled = stack.size > 1) { stack = stack.dropLast(1) }
    val push: (String) -> Unit = { screen -> stack = stack + screen }
    when (val top = stack.last()) {
        HOME -> WatchHomeScreen(
            phone = phone.display,
            trails = shelf?.trails,
            following = following,
            onOpenPhone = { push(PHONE) },
            onOpenFollow = { push(FOLLOW) },
            onOpenTrail = { push(TRAIL_PREFIX + it) }
        )
        PHONE -> PhoneRecordingRoute()
        FOLLOW -> {
            val state = following
            if (state == null) {
                LaunchedEffect(Unit) { stack = stack.dropLast(1) }
            } else {
                TrailFollowScreen(
                    state = state,
                    onStop = viewModel::stopFollowing,
                    onDismissCue = viewModel::dismissCue
                )
            }
        }
        else -> TrailRoute(
            hikeId = top.removePrefix(TRAIL_PREFIX),
            viewModel = viewModel,
            isFollowing = following?.hikeId == top.removePrefix(TRAIL_PREFIX),
            onFollowing = { stack = stack.dropLast(1) + FOLLOW },
            onGone = { stack = stack.dropLast(1) }
        )
    }
}

/**
 * A kept trail. Following asks for precise location the first time, as the phone does when
 * following starts, never at launch.
 */
@Composable
private fun TrailRoute(
    hikeId: String,
    viewModel: TrailsViewModel,
    isFollowing: Boolean,
    onFollowing: () -> Unit,
    onGone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shelf by viewModel.shelf.collectAsStateWithLifecycle()
    val trail = shelf?.trail(hikeId)
    var needsPermission by rememberSaveable { mutableStateOf(false) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (viewModel.hasPreciseLocation() && viewModel.follow(hikeId)) {
            needsPermission = false
            onFollowing()
        } else {
            needsPermission = true
        }
    }
    if (trail == null) {
        if (shelf != null) LaunchedEffect(hikeId) { onGone() }
        return
    }
    TrailDetailScreen(
        trail = trail,
        isFollowing = isFollowing,
        needsPermission = needsPermission,
        onFollow = {
            if (viewModel.hasPreciseLocation()) {
                if (viewModel.follow(hikeId)) onFollowing()
            } else {
                permissions.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                )
            }
        },
        onOpenFollow = onFollowing,
        onRemove = {
            viewModel.remove(hikeId)
            onGone()
        },
        modifier = modifier
    )
}

/**
 * Collects the phone's hike for [PhoneRecordingScreen] and keeps the phone's watching lease open
 * while the screen is started.
 */
@Composable
fun PhoneRecordingRoute(modifier: Modifier = Modifier, viewModel: PhoneRecordingViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.keepWatching() }
    }
    PhoneRecordingScreen(
        state = state,
        onPress = viewModel::press,
        onAcknowledgeRefusal = viewModel::acknowledgeRefusal,
        modifier = modifier
    )
}

/** Asks once for the notification permission the ongoing activities need, the first time the app opens. */
@Composable
private fun NotificationPermissionRequest() {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
