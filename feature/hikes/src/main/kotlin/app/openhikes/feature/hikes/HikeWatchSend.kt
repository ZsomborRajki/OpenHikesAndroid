package app.openhikes.feature.hikes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.openhikes.core.data.WatchTrailSender
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WatchTrailSendOutcome
import app.openhikes.core.ui.components.NeutralButton
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.InteractionHaptics
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * *Send to Watch* on a hike's screen.
 *
 * @property isWatchNearby whether a watch with OpenHikes is in reach now; without one the button
 *   is not shown at all, so a phone with no watch has no dead button.
 * @property outcome what the last send came to, shown under the button until the next send.
 */
data class HikeWatchSendState(
    val isWatchNearby: Boolean = false,
    val isSending: Boolean = false,
    val outcome: WatchTrailSendOutcome? = null
) {
    /** Shown while a watch is near, and while a send started then is still saying how it went. */
    val isOffered: Boolean
        get() = isWatchNearby || isSending || outcome != null
}

/**
 * Holds *Send to Watch* for one hike: whether a watch is near, and one send at a time.
 */
internal class HikeWatchSend(
    private val hikeId: HikeId,
    private val sender: WatchTrailSender,
    private val scope: CoroutineScope
) {
    private val progress = MutableStateFlow(HikeWatchSendState())
    private val feedback = InteractionHaptics()
    val haptics = feedback.changes

    val state: StateFlow<HikeWatchSendState> = combine(
        sender.isWatchNearby.onStart { emit(false) }.catch { emit(false) },
        progress
    ) { nearby, sending -> sending.copy(isWatchNearby = nearby) }
        .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), HikeWatchSendState())

    /** A second press while one send is under way is dropped, so a double tap sends once. */
    fun send() {
        if (progress.value.isSending) return
        progress.value = HikeWatchSendState(isSending = true)
        scope.launch {
            val outcome = sender.send(hikeId)
            progress.value = HikeWatchSendState(outcome = outcome)
            feedback.signal(
                if (outcome == WatchTrailSendOutcome.SENT) InteractionHaptic.SUCCEEDED else InteractionHaptic.FAILED
            )
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

/**
 * What a hike's screen needs for *Send to Watch*: its state, read only in the button's own leaf,
 * and the press.
 */
@Stable
class HikeWatchSendControl(val state: StateFlow<HikeWatchSendState>, val onSend: () -> Unit) {
    companion object {
        /** No watch: what a screen shows when nothing feeds it *Send to Watch*. */
        val None = HikeWatchSendControl(MutableStateFlow(HikeWatchSendState())) {}
    }
}

@Composable
internal fun HikeSendToWatchButton(state: HikeWatchSendState, onSend: () -> Unit, modifier: Modifier = Modifier) {
    if (!state.isOffered) return
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        NeutralButton(
            onClick = onSend,
            enabled = !state.isSending,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(OpenHikesTestTags.HIKE_SEND_TO_WATCH_BUTTON)
        ) {
            if (state.isSending) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(ButtonDefaults.IconSize))
            } else {
                Icon(
                    painter = painterResource(OpenHikesIcons.Watch),
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize)
                )
            }
            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
            Text(
                text = stringResource(
                    if (state.isSending) {
                        R.string.hike_detail_send_to_watch_sending
                    } else {
                        R.string.hike_detail_send_to_watch
                    }
                ),
                textAlign = TextAlign.Center
            )
        }
        val outcome = state.outcome?.let { outcomeText(it) }
        if (outcome != null) {
            Text(
                text = outcome,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag(OpenHikesTestTags.HIKE_SEND_TO_WATCH_STATUS)
            )
        }
    }
}

@Composable
private fun outcomeText(outcome: WatchTrailSendOutcome): String = stringResource(
    when (outcome) {
        WatchTrailSendOutcome.SENT -> R.string.hike_detail_send_to_watch_sent
        WatchTrailSendOutcome.UNREACHABLE -> R.string.hike_detail_send_to_watch_unreachable
        WatchTrailSendOutcome.TOO_LONG -> R.string.hike_detail_send_to_watch_too_long
        WatchTrailSendOutcome.NO_TRAIL -> R.string.hike_detail_send_to_watch_no_trail
    }
)
