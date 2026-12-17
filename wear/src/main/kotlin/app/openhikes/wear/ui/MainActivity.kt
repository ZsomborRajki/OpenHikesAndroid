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
import androidx.wear.compose.material3.SwipeToDismissBox
import app.openhikes.core.model.WatchTrail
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
private const val NO_SCREEN = "none"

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
    val pop: () -> Unit = { stack = stack.dropLast(1) }
    BackHandler(enabled = stack.size > 1, onBack = pop)
    val push: (String) -> Unit = { screen -> stack = stack + screen }
    val screen: @Composable (String) -> Unit = { key ->
        when (key) {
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
                    LaunchedEffect(Unit) { if (stack.last() == FOLLOW) pop() }
                } else {
                    TrailFollowScreen(
                        state = state,
                        onStop = viewModel::stopFollowing,
                        onDismissCue = viewModel::dismissCue
                    )
                }
            }
            else -> {
                val hikeId = key.removePrefix(TRAIL_PREFIX)
                TrailRoute(
                    trail = shelf?.trail(hikeId),
                    isShelfLoaded = shelf != null,
                    isFollowing = following?.hikeId == hikeId,
                    hasPreciseLocation = viewModel::hasPreciseLocation,
                    onFollow = { viewModel.follow(hikeId) },
                    onRemove = { viewModel.remove(hikeId) },
                    onFollowing = { stack = stack.dropLast(1) + FOLLOW },
                    onGone = { if (stack.last() == key) pop() }
                )
            }
        }
    }
    ScreenStack(stack = stack, onPop = pop, screen = screen)
}

/**
 * The top screen of [stack]. The watch's swipe from the left edge goes back one screen, with the
 * screen below drawn underneath as it is dragged; on the home screen it is the system's, and
 * leaves the app.
 */
@Composable
private fun ScreenStack(stack: List<String>, onPop: () -> Unit, screen: @Composable (String) -> Unit) {
    val top = stack.last()
    val below = stack.getOrNull(stack.lastIndex - 1)
    SwipeToDismissBox(
        onDismissed = onPop,
        backgroundKey = below ?: NO_SCREEN,
        contentKey = top,
        userSwipeEnabled = below != null
    ) { isBackground ->
        if (!isBackground) {
            screen(top)
        } else if (below != null) {
            screen(below)
        }
    }
}

/**
 * A kept trail. Following asks for precise location the first time, as the phone does when
 * following starts, never at launch.
 */
@Composable
private fun TrailRoute(
    trail: WatchTrail?,
    isShelfLoaded: Boolean,
    isFollowing: Boolean,
    hasPreciseLocation: () -> Boolean,
    onFollow: () -> Boolean,
    onRemove: () -> Unit,
    onFollowing: () -> Unit,
    onGone: () -> Unit,
    modifier: Modifier = Modifier
) {
    var needsPermission by rememberSaveable { mutableStateOf(false) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        needsPermission = !(hasPreciseLocation() && onFollow())
        if (!needsPermission) onFollowing()
    }
    if (trail == null) {
        if (isShelfLoaded) LaunchedEffect(Unit) { onGone() }
        return
    }
    TrailDetailScreen(
        trail = trail,
        isFollowing = isFollowing,
        needsPermission = needsPermission,
        onFollow = {
            when {
                !hasPreciseLocation() -> permissions.launch(LOCATION_PERMISSIONS)
                onFollow() -> onFollowing()
            }
        },
        onOpenFollow = onFollowing,
        onRemove = {
            onRemove()
            onGone()
        },
        modifier = modifier
    )
}

private val LOCATION_PERMISSIONS = arrayOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.ACCESS_COARSE_LOCATION
)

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
