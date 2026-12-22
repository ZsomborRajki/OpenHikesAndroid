package app.openhikes.shell

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.designsystem.theme.mapControlSurface
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val MyLocationTouchTarget = 48.dp
private val EmptyTrackingModeFlow: StateFlow<HikerTrackingMode> = MutableStateFlow(HikerTrackingMode.FREE)

/**
 * Isolated My Location button state hosted inside [MapFloatingControls]. The tracking mode is
 * passed as a flow so that following the hiker never recomposes the surrounding map chrome.
 */
@Immutable
data class MapMyLocationChromeState(
    val trackingModeFlow: StateFlow<HikerTrackingMode> = EmptyTrackingModeFlow,
    val onTap: () -> Unit = {}
)

@Immutable
internal data class MyLocationPermissionCallbacks(
    val onPromptShown: (Long) -> Unit = {},
    val onResult: (Boolean) -> Unit = {},
    val onDismissDeniedNotice: () -> Unit = {}
)

/**
 * Floating button that centers the map on the hiker. Its icon tells the three tracking states
 * apart: an empty crosshair while the camera is free, a filled one while following, and a heading
 * arrow while the map turns with the hiker. The arrow is deliberately not a compass, so it never
 * looks like the north-pointing compass the toolbar shows at the same time.
 */
@Composable
internal fun MyLocationButton(chrome: MapMyLocationChromeState, modifier: Modifier = Modifier) {
    val mode by chrome.trackingModeFlow.collectAsStateWithLifecycle()
    val isTracking = mode != HikerTrackingMode.FREE
    val stateLabel = stringResource(
        when (mode) {
            HikerTrackingMode.FREE -> R.string.map_my_location_state_free
            HikerTrackingMode.FOLLOW -> R.string.map_my_location_state_follow
            HikerTrackingMode.FOLLOW_HEADING -> R.string.map_my_location_state_heading
        }
    )
    FloatingActionButton(
        onClick = chrome.onTap,
        containerColor = MaterialTheme.colorScheme.mapControlSurface,
        contentColor = if (isTracking) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 4.dp),
        modifier = modifier
            .size(MapActionSize)
            .semantics { stateDescription = stateLabel }
            .testTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON)
    ) {
        Icon(
            painter = painterResource(
                when (mode) {
                    HikerTrackingMode.FREE -> OpenHikesIcons.LocationSearching
                    HikerTrackingMode.FOLLOW -> OpenHikesIcons.MyLocation
                    HikerTrackingMode.FOLLOW_HEADING -> OpenHikesIcons.Navigation
                }
            ),
            contentDescription = stringResource(R.string.map_my_location_description)
        )
    }
}

/**
 * Shell-level host for the location permission prompt requested by the My Location button, and
 * for the notice shown when the hiker declines it.
 *
 * The prompt is consumed the moment it is launched, so a configuration change while the system
 * dialog is up cannot launch it a second time.
 */
@Composable
internal fun MyLocationPermissionHost(
    permissionRequestToken: Long?,
    showDeniedNotice: Boolean,
    callbacks: MyLocationPermissionCallbacks
) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        // Android answers nothing at all for a question it withdrew, which is no refusal.
        if (granted || grants.isNotEmpty()) callbacks.onResult(granted)
    }

    LaunchedEffect(permissionRequestToken) {
        val token = permissionRequestToken ?: return@LaunchedEffect
        callbacks.onPromptShown(token)
        launcher.launch(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        )
    }

    if (showDeniedNotice) {
        MyLocationDeniedDialog(onDismiss = callbacks.onDismissDeniedNotice)
    }
}

@Composable
private fun MyLocationDeniedDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.MAP_MY_LOCATION_DENIED_DIALOG),
        title = { Text(text = stringResource(R.string.map_my_location_denied_title)) },
        text = { Text(text = stringResource(R.string.map_my_location_denied_body)) },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                },
                modifier = Modifier.defaultMinSize(minHeight = MyLocationTouchTarget)
            ) {
                Text(text = stringResource(R.string.map_my_location_denied_settings))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = MyLocationTouchTarget)
            ) {
                Text(text = stringResource(R.string.map_my_location_denied_dismiss))
            }
        }
    )
}
