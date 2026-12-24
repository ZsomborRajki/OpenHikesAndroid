package app.openhikes.feature.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.nonInteractiveScrollbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.BackgroundTrailTrackingStatus
import app.openhikes.core.ui.testing.BackgroundTrailTrackingTestTags
import app.openhikes.core.ui.testing.NotificationsOffTestTags

private val StatusHorizontalPadding = 16.dp
private val StatusBottomPadding = 12.dp
private val StatusIconSize = 20.dp
private val StatusTouchTargetMinSize = 48.dp

/** Material's own space above and below a dialog's title. */
private val DisclosureTitleSpacing = 16.dp

/** Puts the scrollbar in the dialog's margin, clear of the text. */
private val DisclosureScrollbarOffset = 12.dp

/**
 * *Background Trail Tracking*: the switch, and under it a line saying what it is doing. The switch
 * shows the hiker's choice; when Android doesn't let it run, the line says why, in a row that
 * stays (a grant can be withdrawn in Android's settings with the switch on, and nothing taps to
 * raise an alert then), with the way to the Android settings page that puts it right under it.
 * Like iOS's own Background App Refresh warning, a restricted battery is said too, rather than
 * claiming to watch; nothing here promises how soon an arrival is noticed, which Android decides.
 */
@Composable
internal fun BackgroundTrailTrackingRows(
    isOn: Boolean,
    setting: BackgroundTrackingSetting,
    onCheckedChange: (Boolean) -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit = onOpenAppSettings
) {
    SettingsSwitchRow(
        title = stringResource(R.string.settings_background_tracking_title),
        summary = stringResource(R.string.settings_background_tracking_summary),
        checked = isOn,
        onCheckedChange = onCheckedChange,
        testTag = BackgroundTrailTrackingTestTags.TOGGLE
    )
    if (!isOn) return
    when (setting.status) {
        BackgroundTrailTrackingStatus.OFF -> Unit
        BackgroundTrailTrackingStatus.NEEDS_LOCATION_ALL_THE_TIME -> AccessWarning(
            text = stringResource(R.string.settings_background_tracking_needs_all_the_time),
            onOpenAppSettings = onOpenAppSettings
        )
        BackgroundTrailTrackingStatus.NEEDS_PRECISE_LOCATION -> AccessWarning(
            text = stringResource(R.string.settings_background_tracking_needs_precise),
            onOpenAppSettings = onOpenAppSettings
        )
        BackgroundTrailTrackingStatus.NEEDS_NOTIFICATIONS -> AccessWarning(
            text = stringResource(R.string.settings_background_tracking_needs_notifications),
            onOpenAppSettings = onOpenNotificationSettings
        )
        BackgroundTrailTrackingStatus.BATTERY_RESTRICTED -> AccessWarning(
            text = stringResource(R.string.settings_background_tracking_battery_restricted),
            onOpenAppSettings = onOpenAppSettings
        )
        BackgroundTrailTrackingStatus.WAITING_FOR_TRAIL ->
            StatusLine(text = stringResource(R.string.settings_background_tracking_waiting))
        BackgroundTrailTrackingStatus.WATCHING -> StatusLine(
            text = setting.watchedTrailTitle?.let { title ->
                stringResource(R.string.settings_background_tracking_watching, title)
            } ?: stringResource(R.string.settings_background_tracking_waiting)
        )
    }
}

@Composable
private fun StatusLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = StatusHorizontalPadding, end = StatusHorizontalPadding, bottom = StatusBottomPadding)
            .testTag(BackgroundTrailTrackingTestTags.STATUS)
    )
}

/**
 * Why a hike shows no notification, or not all of them, and the way to Android's page that turns
 * them on. It opens that page rather than asking again: Android puts up no question once it was
 * refused twice.
 */
@Composable
internal fun NotificationsOffWarning(onOpenNotificationSettings: () -> Unit) {
    AccessWarning(
        text = stringResource(R.string.settings_notifications_off),
        onOpenAppSettings = onOpenNotificationSettings,
        textTag = NotificationsOffTestTags.WARNING,
        openSettingsTag = NotificationsOffTestTags.OPEN_SETTINGS
    )
}

@Composable
private fun AccessWarning(
    text: String,
    onOpenAppSettings: () -> Unit,
    textTag: String = BackgroundTrailTrackingTestTags.STATUS,
    openSettingsTag: String = BackgroundTrailTrackingTestTags.OPEN_SETTINGS
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = StatusHorizontalPadding)
            .padding(bottom = StatusBottomPadding / 2)
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Warning),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(StatusIconSize)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag(textTag)
            )
        }
        TextButton(
            onClick = onOpenAppSettings,
            modifier = Modifier
                .defaultMinSize(minHeight = StatusTouchTargetMinSize)
                .testTag(openSettingsTag)
        ) {
            Text(text = stringResource(R.string.settings_background_tracking_open_settings))
        }
    }
}

/**
 * What location all the time is for, shown before Android is asked for it, as Google Play requires
 * of every app using location in the background: that it collects location, for which feature,
 * that it does so while the app is closed, and that the location stays on the phone. Android words
 * the choice to pick differently on each phone, so [optionLabel] is its own label for it, when
 * known.
 */
@Composable
internal fun BackgroundTrackingDisclosureDialog(optionLabel: String, onContinue: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(BackgroundTrailTrackingTestTags.DISCLOSURE),
        text = { BackgroundTrackingDisclosureContent(optionLabel) },
        confirmButton = {
            TextButton(
                onClick = onContinue,
                modifier = Modifier
                    .defaultMinSize(minHeight = StatusTouchTargetMinSize)
                    .testTag(BackgroundTrailTrackingTestTags.DISCLOSURE_CONTINUE)
            ) {
                Text(text = stringResource(R.string.settings_background_tracking_disclosure_continue))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minHeight = StatusTouchTargetMinSize)
                    .testTag(BackgroundTrailTrackingTestTags.DISCLOSURE_NOT_NOW)
            ) {
                Text(text = stringResource(R.string.settings_background_tracking_disclosure_not_now))
            }
        }
    )
}

/**
 * The disclosure from its icon to its last line, in one scroll above the buttons. Material keeps a
 * dialog's own title in place: on a phone held sideways at 200% text the title alone fills the
 * dialog and leaves the text no height to scroll in, so here the title scrolls with it. Where not
 * all of it fits, a scrollbar says so from the start and never fades: a title or line that ends
 * exactly at the edge reads as the last one.
 */
@Composable
private fun BackgroundTrackingDisclosureContent(optionLabel: String) {
    val scroll = rememberScrollState()
    val scrollbar = scroll.scrollIndicatorState?.let { indicator ->
        Modifier.nonInteractiveScrollbar(
            state = indicator,
            orientation = Orientation.Vertical,
            thumbColor = MaterialTheme.colorScheme.outline,
            // Material's own 90% throws while drawing when the text gets 28 to 30dp: it is then less
            // than the shortest thumb. At the whole track it never is, and a shorter track draws none.
            thumbMaxLengthFraction = 1f,
            isFadeEnabled = false,
            crossAxisTrackInset = -DisclosureScrollbarOffset
        )
    } ?: Modifier
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = scrollbar.verticalScroll(scroll)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.MyLocation),
            contentDescription = null,
            tint = AlertDialogDefaults.iconContentColor
        )
        Text(
            text = stringResource(R.string.settings_background_tracking_disclosure_title),
            style = MaterialTheme.typography.headlineSmall,
            color = AlertDialogDefaults.titleContentColor,
            modifier = Modifier.padding(vertical = DisclosureTitleSpacing)
        )
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text = stringResource(R.string.settings_background_tracking_disclosure_body))
            if (optionLabel.isNotBlank()) {
                Text(text = stringResource(R.string.settings_background_tracking_disclosure_steps, optionLabel))
            }
        }
    }
}

/**
 * Android's prompts, each only when OpenHikes does not hold it yet, in an order that reads as one
 * request: location while in use (Android grants all the time only on top of it), notifications
 * (without them a walk started with the app closed would run unseen, so nothing is watched for),
 * and last location all the time, which Android answers by opening its own settings page. Precise
 * location declined ends the run; any other step declined lets the next one ask. The switch's row
 * then says what is missing.
 */
@Composable
internal fun BackgroundLocationPrompts(
    prompt: BackgroundLocationPrompt?,
    onAnswered: () -> Unit,
    onHandled: (Long) -> Unit
) {
    val context = LocalContext.current
    val allTheTime = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onAnswered()
    }
    val askAllTheTime = {
        if (!context.holds(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
            allTheTime.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onAnswered()
        askAllTheTime()
    }
    val askNotificationsThenAllTheTime = {
        if (context.holds(Manifest.permission.POST_NOTIFICATIONS)) {
            askAllTheTime()
        } else {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val whileInUse = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        onAnswered()
        if (grants[Manifest.permission.ACCESS_FINE_LOCATION] == true) askNotificationsThenAllTheTime()
    }
    LaunchedEffect(prompt) {
        if (prompt == null) return@LaunchedEffect
        if (context.holds(Manifest.permission.ACCESS_FINE_LOCATION)) {
            askNotificationsThenAllTheTime()
        } else {
            whileInUse.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
        onHandled(prompt.id)
    }
}

private fun Context.holds(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

private fun openAppSettings(context: Context) {
    context.openSettingsPage(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    )
}

/** Android's notification settings for OpenHikes, where the app and each of its channels are allowed. */
private fun openNotificationSettings(context: Context) {
    context.openSettingsPage(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    )
}

private fun Context.openSettingsPage(intent: Intent) {
    try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // A phone without that page leaves nothing to open; the row keeps saying why.
    }
}

/**
 * [BackgroundTrackingActions] for the route: the hiker's choices go to [onChange] and the
 * disclosure's buttons, and *Open Settings* opens Android's page for OpenHikes.
 */
@Composable
internal fun rememberBackgroundTrackingActions(
    onChange: (Boolean) -> Unit,
    onDisclosureContinue: () -> Unit,
    onDisclosureDismiss: () -> Unit
): BackgroundTrackingActions {
    val context = LocalContext.current
    return remember(context, onChange, onDisclosureContinue, onDisclosureDismiss) {
        BackgroundTrackingActions(
            optionLabel = context.packageManager.backgroundPermissionOptionLabel.toString(),
            onChange = onChange,
            onDisclosureContinue = onDisclosureContinue,
            onDisclosureDismiss = onDisclosureDismiss,
            onOpenAppSettings = { openAppSettings(context) },
            onOpenNotificationSettings = { openNotificationSettings(context) }
        )
    }
}

/** What the *Background Trail Tracking* rows and their explanation call back into. */
@Immutable
data class BackgroundTrackingActions(
    /** Android's own label for *Allow all the time* on this phone, named in the explanation. */
    val optionLabel: String = "",
    val onChange: (Boolean) -> Unit = {},
    val onDisclosureContinue: () -> Unit = {},
    val onDisclosureDismiss: () -> Unit = {},
    val onOpenAppSettings: () -> Unit = {},
    val onOpenNotificationSettings: () -> Unit = {}
)
