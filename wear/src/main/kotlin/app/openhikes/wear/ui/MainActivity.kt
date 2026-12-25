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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.wear.compose.foundation.AmbientModeManager
import androidx.wear.compose.foundation.LocalAmbientModeManager
import androidx.wear.compose.foundation.rememberAmbientModeManager
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.SwipeToDismissBox
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.record.WatchRecordingState
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * The watch app's single activity, holding a small stack of screens: home, the hike this watch
 * records, the phone's hike, a kept trail, the trail being followed, and a trail's map. Back (the
 * swipe from the edge) pops one.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var notificationRefusal: WatchNotificationRefusal

    private var openRequest by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openRequest = screenRequested(intent)
        setContent {
            WatchRoot {
                WatchApp(notificationRefusal, openRequest = openRequest, onOpenHandled = { openRequest = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        screenRequested(intent)?.let { openRequest = it }
    }

    private fun screenRequested(intent: Intent?): String? = when {
        intent == null -> null
        intent.getBooleanExtra(EXTRA_OPEN_RECORD, false) -> RECORD
        intent.getBooleanExtra(EXTRA_OPEN_FOLLOW, false) -> FOLLOW
        intent.getBooleanExtra(EXTRA_OPEN_PHONE, false) -> PHONE
        else -> null
    }

    companion object {
        /** Opens the trail being followed. */
        const val EXTRA_OPEN_FOLLOW = "app.openhikes.wear.OPEN_FOLLOW"

        /** Opens the phone's recording screen. */
        const val EXTRA_OPEN_PHONE = "app.openhikes.wear.OPEN_PHONE"

        /** Opens the watch's own recording screen, including an interrupted hike. */
        const val EXTRA_OPEN_RECORD = "app.openhikes.wear.OPEN_RECORD"
    }
}

private const val HOME = "home"
private const val PHONE = "phone"
private const val RECORD = "record"
private const val FOLLOW = "follow"
private const val TRAIL_PREFIX = "trail:"
private const val MAP_PREFIX = "map:"
private const val NO_SCREEN = "none"

/**
 * The watch's theme and scaffold, with the activity's ambient state provided so the recording
 * clocks drop their seconds when the wrist drops and the scaffold's time of day keeps showing.
 */
@Composable
internal fun WatchRoot(
    ambientModeManager: AmbientModeManager = rememberAmbientModeManager(),
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalAmbientModeManager provides ambientModeManager) {
        OpenHikesWatchTheme {
            AppScaffold { content() }
        }
    }
}

@Composable
private fun WatchApp(
    notificationRefusal: WatchNotificationRefusal,
    openRequest: String?,
    onOpenHandled: () -> Unit,
    viewModel: TrailsViewModel = hiltViewModel()
) {
    var stack by rememberSaveable { mutableStateOf(listOf(HOME)) }
    val shelf by viewModel.shelf.collectAsStateWithLifecycle()
    val following by viewModel.following.collectAsStateWithLifecycle()
    val followServiceRefusedHikeId by viewModel.followServiceRefusedHikeId.collectAsStateWithLifecycle()
    val followLocationLostHikeId by viewModel.followLocationLostHikeId.collectAsStateWithLifecycle()
    val isLocationOn by viewModel.isLocationOn.collectAsStateWithLifecycle()
    val phone by viewModel.phone.collectAsStateWithLifecycle()
    val recording by viewModel.recording.collectAsStateWithLifecycle()
    val waiting by viewModel.waiting.collectAsStateWithLifecycle()
    val distanceUnit = watchDistanceUnit()
    OnEachShowing(viewModel::onShown)
    if (stack.last() == HOME && openRequest == null) OnEachShowing(viewModel::onHomeShown)
    NotificationPermissionRequest(notificationRefusal, onAnswered = viewModel::onNotificationsAnswered)
    LaunchedEffect(openRequest) {
        if (openRequest != null) {
            stack = listOf(HOME, openRequest)
            onOpenHandled()
        }
    }
    val pop: () -> Unit = { stack = stack.dropLast(1) }
    BackHandler(enabled = stack.size > 1, onBack = pop)
    val push: (String) -> Unit = { screen -> stack = stack + screen }
    val leave: (String) -> Unit = { screen -> if (stack.last() == screen) pop() }
    ScreenStack(stack = stack, onPop = pop) { key ->
        when {
            key == HOME ->
                HomeRoute(recording, waiting, phone.display, shelf?.trails, following, distanceUnit, onOpen = push)
            key == PHONE -> PhoneRecordingRoute(distanceUnit)
            key == RECORD -> WatchRecordingRoute(distanceUnit)
            key == FOLLOW -> FollowRoute(
                state = following,
                distanceUnit = distanceUnit,
                onOpenMap = { push(MAP_PREFIX + it) },
                onStop = viewModel::stopFollowing,
                onDismissCue = viewModel::dismissCue,
                onGone = {
                    stack = stackAfterFollowGone(stack, followServiceRefusedHikeId ?: followLocationLostHikeId, shelf)
                }
            )
            key.startsWith(MAP_PREFIX) -> TrailMapRoute(
                hikeId = key.removePrefix(MAP_PREFIX),
                shelf = shelf,
                following = following,
                distanceUnit = distanceUnit,
                onDismissCue = viewModel::dismissCue,
                onGone = { leave(key) }
            )
            else -> KeptTrailRoute(
                hikeId = key.removePrefix(TRAIL_PREFIX),
                shelf = shelf,
                distanceUnit = distanceUnit,
                isLocationOn = isLocationOn,
                onOpenMap = { push(MAP_PREFIX + it) },
                onFollowing = { stack = stack.dropLast(1) + FOLLOW },
                onGone = { leave(key) }
            )
        }
    }
}

/** The unit every screen shows its figures in, collected once for the whole app. */
@Composable
private fun watchDistanceUnit(viewModel: DistanceUnitViewModel = hiltViewModel()): DistanceUnit {
    val distanceUnit by viewModel.distanceUnit.collectAsStateWithLifecycle()
    return distanceUnit
}

/** The home list, whose rows open the screens of their own keys, and whether the watch is full. */
@Composable
private fun HomeRoute(
    watch: WatchRecordingState,
    waiting: WaitingWalks,
    phone: WatchPhoneRecordingDisplay,
    trails: List<WatchTrail>?,
    following: TrailFollowState?,
    distanceUnit: DistanceUnit,
    onOpen: (String) -> Unit,
    storage: WatchStorageViewModel = hiltViewModel()
) {
    val isStorageFull by storage.isFull.collectAsStateWithLifecycle()
    OnEachShowing(storage::onShown)
    WatchHomeScreen(
        watch = watch,
        waitingCount = waiting.waitingIds.size,
        phone = phone,
        trails = trails,
        following = following,
        distanceUnit = distanceUnit,
        onOpenRecord = { onOpen(RECORD) },
        onOpenPhone = { onOpen(PHONE) },
        onOpenFollow = { onOpen(FOLLOW) },
        onOpenTrail = { onOpen(TRAIL_PREFIX + it) },
        isStorageFull = isStorageFull
    )
}

/**
 * Off the screen of a follow that is over: back to its trail when the follow did not end as the
 * hiker asked ([endedHikeId]: Android refused its service, or its fixes ended), which says why.
 */
private fun stackAfterFollowGone(stack: List<String>, endedHikeId: String?, shelf: WatchTrailShelf?): List<String> {
    if (stack.lastOrNull() != FOLLOW) return stack
    return if (endedHikeId != null && shelf?.trail(endedHikeId) != null) {
        stack.dropLast(1) + (TRAIL_PREFIX + endedHikeId)
    } else {
        stack.dropLast(1)
    }
}

/** The trail being followed, until the follow is over and [onGone] takes the screen away. */
@Composable
internal fun FollowRoute(
    state: TrailFollowState?,
    distanceUnit: DistanceUnit,
    onOpenMap: (String) -> Unit,
    onStop: () -> Unit,
    onDismissCue: (Int) -> Unit,
    onGone: () -> Unit,
    viewModel: FollowPositionViewModel = hiltViewModel()
) {
    // Kept a state and read only for its age: it changes with every fix, which the screen's words do not.
    val position = viewModel.position.collectAsStateWithLifecycle()
    if (state == null) {
        LaunchedEffect(Unit) { onGone() }
    } else {
        TrailFollowScreen(
            state = state,
            position = position,
            elapsedRealtimeMillis = viewModel::elapsedRealtimeMillis,
            distanceUnit = distanceUnit,
            onOpenMap = { onOpenMap(state.hikeId) },
            onStop = onStop,
            onDismissCue = onDismissCue
        )
    }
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

/** The kept trail [hikeId] for [TrailRoute], with what following and removing it came to. */
@Composable
private fun KeptTrailRoute(
    hikeId: String,
    shelf: WatchTrailShelf?,
    distanceUnit: DistanceUnit,
    isLocationOn: Boolean,
    onOpenMap: (String) -> Unit,
    onFollowing: () -> Unit,
    onGone: () -> Unit,
    viewModel: TrailsViewModel = hiltViewModel()
) {
    val following by viewModel.following.collectAsStateWithLifecycle()
    val serviceRefusedHikeId by viewModel.followServiceRefusedHikeId.collectAsStateWithLifecycle()
    val locationLostHikeId by viewModel.followLocationLostHikeId.collectAsStateWithLifecycle()
    val removeFailedHikeId by viewModel.removeFailedHikeId.collectAsStateWithLifecycle()
    TrailRoute(
        trail = shelf?.trail(hikeId),
        distanceUnit = distanceUnit,
        isShelfLoaded = shelf != null,
        isFollowing = following?.hikeId == hikeId,
        removeFailed = removeFailedHikeId == hikeId,
        serviceRefused = serviceRefusedHikeId == hikeId,
        hasPreciseLocation = viewModel::hasPreciseLocation,
        onFollow = { viewModel.follow(hikeId) },
        onOpenMap = { onOpenMap(hikeId) },
        onRemove = { viewModel.remove(hikeId) },
        onFollowing = onFollowing,
        onGone = onGone,
        locationOff = locationLostHikeId == hikeId && !isLocationOn
    )
}

/**
 * A kept trail. Following asks for precise location the first time, as the phone does when
 * following starts, never at launch. Remove closes the screen only once the shelf no longer has
 * the trail; a removal the watch could not save keeps it open, saying so. A follow Location being off
 * kept from starting, or ended, offers the watch's setting while it is off ([locationOff]); Follow is
 * there again once it is on, and nothing follows by itself.
 */
@Composable
internal fun TrailRoute(
    trail: WatchTrail?,
    distanceUnit: DistanceUnit,
    isShelfLoaded: Boolean,
    isFollowing: Boolean,
    removeFailed: Boolean,
    serviceRefused: Boolean,
    hasPreciseLocation: () -> Boolean,
    onFollow: () -> Boolean,
    onOpenMap: () -> Unit,
    onRemove: () -> Unit,
    onFollowing: () -> Unit,
    onGone: () -> Unit,
    modifier: Modifier = Modifier,
    locationOff: Boolean = false
) {
    val context = LocalContext.current
    var needsPermission by rememberSaveable { mutableStateOf(false) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val hasLocation = hasPreciseLocation()
        needsPermission = !hasLocation
        if (hasLocation && onFollow()) onFollowing()
    }
    if (trail == null) {
        if (isShelfLoaded) LaunchedEffect(Unit) { onGone() }
        return
    }
    TrailDetailScreen(
        trail = trail,
        distanceUnit = distanceUnit,
        isFollowing = isFollowing,
        needsPermission = needsPermission,
        serviceRefused = serviceRefused,
        onFollow = {
            when {
                !hasPreciseLocation() -> permissions.launch(LOCATION_PERMISSIONS)
                else -> {
                    // Allowed meanwhile in Settings: the earlier prompt no longer applies.
                    needsPermission = false
                    if (onFollow()) onFollowing()
                }
            }
        },
        onOpenFollow = onFollowing,
        onOpenMap = onOpenMap,
        onRemove = onRemove,
        modifier = modifier,
        removeFailed = removeFailed,
        locationOff = locationOff,
        onOpenLocationSettings = context::openLocationSettings
    )
}

private val LOCATION_PERMISSIONS = arrayOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.ACCESS_COARSE_LOCATION
)

/**
 * Collects the watch's own hike for [WatchRecordingScreen]. Start, and Continue after an
 * interruption, ask for precise location the first time, never at launch; the one asked for runs
 * once it is allowed. One that Location being off stopped does not run once it is on: the hiker
 * comes back from the settings to its button.
 */
@Composable
internal fun WatchRecordingRoute(
    distanceUnit: DistanceUnit,
    modifier: Modifier = Modifier,
    viewModel: WatchRecordingViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val waiting by viewModel.waiting.collectAsStateWithLifecycle()
    val isLocationOn by viewModel.isLocationOn.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var needsPermission by rememberSaveable { mutableStateOf(false) }
    var afterPermission by rememberSaveable { mutableStateOf<String?>(null) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        needsPermission = !viewModel.hasPreciseLocation()
        when {
            // Resume checks permission itself and answers each refusal, even a repeated one.
            afterPermission == AFTER_PERMISSION_RESUME -> viewModel.resume()
            needsPermission -> Unit
            afterPermission == AFTER_PERMISSION_CONTINUE -> viewModel.continueInterrupted()
            else -> viewModel.start()
        }
        afterPermission = null
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onShown() }
    // The screen's model lives as long as this screen, so the launcher and the activity key the actions.
    val actions = remember(permissions, context) {
        fun withLocation(after: String, run: () -> Unit) {
            if (viewModel.hasPreciseLocation()) {
                // Allowed meanwhile in Settings: the earlier refusal no longer applies.
                needsPermission = false
                run()
            } else {
                afterPermission = after
                permissions.launch(LOCATION_PERMISSIONS)
            }
        }
        WatchRecordingActions(
            onStart = { withLocation(AFTER_PERMISSION_START, viewModel::start) },
            onPause = viewModel::pause,
            onResume = { withLocation(AFTER_PERMISSION_RESUME, viewModel::resume) },
            onStop = viewModel::stop,
            onContinue = { withLocation(AFTER_PERMISSION_CONTINUE, viewModel::continueInterrupted) },
            onSaveInterrupted = viewModel::saveInterrupted,
            onRetrySave = viewModel::retrySave,
            onRetryRead = viewModel::retryRead,
            onDiscard = viewModel::discard,
            onAcknowledge = viewModel::acknowledge,
            onRetryRejected = viewModel::retryRejected,
            onDiscardRejected = viewModel::discardRejected,
            onOpenLocationSettings = context::openLocationSettings
        )
    }
    WatchRecordingScreen(
        state = state,
        distanceUnit = distanceUnit,
        waiting = waiting,
        needsPermission = needsPermission,
        actions = actions,
        modifier = modifier,
        isLocationOff = !isLocationOn,
        nowEpochMillis = viewModel::nowEpochMillis
    )
}

private const val AFTER_PERMISSION_START = "start"
private const val AFTER_PERMISSION_CONTINUE = "continue"
private const val AFTER_PERMISSION_RESUME = "resume"

/**
 * Collects the phone's hike for [PhoneRecordingScreen] and keeps the phone's watching lease open
 * while the screen is started.
 */
@Composable
fun PhoneRecordingRoute(
    distanceUnit: DistanceUnit,
    modifier: Modifier = Modifier,
    viewModel: PhoneRecordingViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.keepWatching() }
    }
    PhoneRecordingScreen(
        state = state,
        distanceUnit = distanceUnit,
        onPress = viewModel::press,
        onAcknowledgeRefusal = viewModel::acknowledgeRefusal,
        modifier = modifier
    )
}

/**
 * Asks once for the notification permission the ongoing activities need, the first time the app
 * opens. [onAnswered] posts what had to wait for it: the notification of an interrupted hike.
 */
@Composable
internal fun NotificationPermissionRequest(refusal: WatchNotificationRefusal, onAnswered: () -> Unit) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) refusal.rememberRefusal()
        onAnswered()
    }
    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted && !refusal.wasRefused()) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
