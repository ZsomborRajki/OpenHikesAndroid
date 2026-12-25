package app.openhikes.shell

import app.openhikes.core.location.HikerPositionFeed
import app.openhikes.core.location.LocationFeed
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.core.model.MyLocationPolicy
import app.openhikes.core.model.MyLocationTapOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Owns the My Location button: the hiker's live dot, the camera tracking mode, and the one-off
 * permission prompt and denial notice.
 *
 * [hikerPosition] and [trackingMode] are shared only while subscribed and this coordinator never
 * collects them itself. The only subscribers are the map renderer and the button, both bound to
 * the started lifecycle, so GPS and compass listeners stop shortly after the app leaves the
 * foreground instead of running for as long as the ViewModel lives.
 *
 * A camera command that frames something else (a searched place, a selected hike) releases
 * tracking; otherwise the next fix would pull the camera straight back to the hiker. The recording
 * screen's moves onto each new point follow the hiker too, so they keep tracking. Turning the
 * map north-up with the compass leaves heading-up for the same reason: the next compass update
 * would turn it back.
 */
internal class MyLocationCoordinator(
    hikerPositionFeed: HikerPositionFeed,
    private val locationFeed: LocationFeed,
    pendingCameraCommand: StateFlow<MapCameraCommand?>,
    scope: CoroutineScope
) {
    private val requestedModeState = MutableStateFlow(HikerTrackingMode.FREE)
    private val permissionRequestState = MutableStateFlow<Long?>(null)
    private val showDeniedNoticeState = MutableStateFlow(false)
    private var lastPermissionToken = 0L
    private val firstShown = CompletableDeferred<GeoCoordinate>()

    val hikerPosition: StateFlow<HikerPosition?> = hikerPositionFeed.position
        .onEach { position -> position?.let { firstShown.complete(it.coordinate) } }
        .stateIn(
            scope = scope,
            // Forget the last position once the feed stops, so returning to the app never draws or
            // follows a dot from before the hiker left; the feed decides afresh what is current.
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS, replayExpirationMillis = 0L),
            initialValue = null
        )

    val trackingMode: StateFlow<HikerTrackingMode> = combine(
        requestedModeState,
        hikerPosition.map { it?.headingDegrees != null }.distinctUntilChanged()
    ) { requested, hasHeading ->
        MyLocationPolicy.reconcile(requested, hasHeading)
    }.stateIn(
        scope = scope,
        // No grace period here: this flow subscribes to [hikerPosition], which already keeps the
        // sensors warm across a configuration change. A second timeout would only stack on top.
        started = SharingStarted.WhileSubscribed(),
        initialValue = HikerTrackingMode.FREE
    )

    /** Whether the hiker has asked the camera to follow them, whatever the feed has delivered yet. */
    val isFollowing: Boolean
        get() = requestedModeState.value != HikerTrackingMode.FREE

    /** Token of a permission prompt waiting to be shown, consumed by [onPermissionPromptShown]. */
    val permissionRequest: StateFlow<Long?> = permissionRequestState.asStateFlow()
    val showDeniedNotice: StateFlow<Boolean> = showDeniedNoticeState.asStateFlow()

    init {
        scope.launch {
            pendingCameraCommand.collect { command ->
                when (command) {
                    is MapCameraCommand.MoveTo ->
                        if (!command.followsHiker) requestedModeState.value = HikerTrackingMode.FREE
                    is MapCameraCommand.FitBounds -> requestedModeState.value = HikerTrackingMode.FREE
                    is MapCameraCommand.ResetNorth -> requestedModeState.update(MyLocationPolicy::onResetNorth)
                    is MapCameraCommand.ZoomIn, is MapCameraCommand.ZoomOut, null -> Unit
                }
            }
        }
    }

    /**
     * The first place the map shows the hiker at, whenever that is. Unlike collecting [hikerPosition],
     * waiting for it turns no sensor on: it comes only while the map is on screen and listens.
     */
    suspend fun firstShownPosition(): GeoCoordinate = firstShown.await()

    fun onButtonTap() {
        locationFeed.refreshPermissionStatus()
        val hasHeading = hikerPosition.value?.headingDegrees != null
        val outcome = MyLocationPolicy.onButtonTap(
            current = MyLocationPolicy.reconcile(requestedModeState.value, hasHeading),
            hasLocationAccess = locationFeed.permissionStatus.value != LocationPermissionStatus.DENIED,
            hasHeading = hasHeading
        )
        when (outcome) {
            MyLocationTapOutcome.RequestPermission -> {
                lastPermissionToken += 1
                permissionRequestState.value = lastPermissionToken
            }
            is MyLocationTapOutcome.Track -> requestedModeState.value = outcome.mode
        }
    }

    fun onPermissionPromptShown(token: Long) {
        if (permissionRequestState.value == token) permissionRequestState.value = null
    }

    fun onPermissionResult(granted: Boolean) {
        locationFeed.refreshPermissionStatus()
        requestedModeState.value = MyLocationPolicy.onPermissionResult(granted)
        showDeniedNoticeState.value = !granted
    }

    fun onDismissDeniedNotice() {
        showDeniedNoticeState.value = false
    }

    fun onUserCameraGesture() {
        requestedModeState.value = MyLocationPolicy.onMapGesture()
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
