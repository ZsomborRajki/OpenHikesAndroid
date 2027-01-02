package app.openhikes.feature.hikes

import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.ui.testing.OpenHikesTestTags

/**
 * [WalkToggleTopBarButton] as its icon alone, for a lowered sheet that has no room for the whole button
 * under the hike's name at large text. TalkBack reads the same words.
 */
@Composable
internal fun WalkToggleIconButton(phase: TrailWalkPhase?, enabled: Boolean, onClick: () -> Unit) {
    val (labelRes, iconRes) = walkToggleLabelAndIcon(phase)
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.testTag(OpenHikesTestTags.WALK_TOGGLE_LOWERED)
    ) {
        Icon(painter = painterResource(iconRes), contentDescription = stringResource(labelRes))
    }
}

/** What the walk button says and shows in [phase], in either form. */
internal fun walkToggleLabelAndIcon(phase: TrailWalkPhase?): Pair<Int, Int> = when (phase) {
    null -> R.string.walk_action_start to OpenHikesIcons.PlayArrow
    TrailWalkPhase.FOLLOWING -> R.string.walk_action_pause to OpenHikesIcons.Pause
    TrailWalkPhase.PAUSED -> R.string.walk_action_resume to OpenHikesIcons.PlayArrow
}
