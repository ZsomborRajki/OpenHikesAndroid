package app.openhikes.feature.hikes

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import app.openhikes.core.data.HikeLinkFailure
import app.openhikes.core.data.HikeLinkRepository
import app.openhikes.core.data.HikeLinkShare
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * *Share Link* and *Stop Sharing Link* on a hike's screen.
 *
 * @property isOffered whether the menu shows *Share Link* at all.
 * @property hasLink whether the hike has a link to stop.
 */
@Immutable
data class HikeLinkState(
    val isOffered: Boolean = false,
    val hasLink: Boolean = false,
    val stage: HikeLinkStage = HikeLinkStage.Idle
)

sealed interface HikeLinkStage {
    data object Idle : HikeLinkStage

    data object Creating : HikeLinkStage

    /** The link is made, and waits for Android's share sheet. */
    data class Ready(val url: String, val title: String) : HikeLinkStage

    data object ConfirmingStop : HikeLinkStage

    data object Stopping : HikeLinkStage

    data class ShareFailed(val failure: HikeLinkFailure) : HikeLinkStage

    /** Some link is not stopped yet, and will be without being asked again. */
    data object StopFailed : HikeLinkStage

    /** Nothing else is shared while one of these is under way. */
    val isBusy: Boolean
        get() = this is Creating || this is Ready || this is Stopping
}

/**
 * Holds one hike's link request: one share or stop at a time. The hike's link is kept wherever
 * the hiker goes meanwhile, but is shown only to one still on the hike's screen.
 */
internal class HikeLinkRequest(
    private val hikeId: HikeId,
    private val links: HikeLinkRepository,
    private val scope: CoroutineScope
) : HikeLinkActions {
    private val stage = MutableStateFlow<HikeLinkStage>(HikeLinkStage.Idle)

    val state: StateFlow<HikeLinkState> =
        combine(links.observeHasLinks(hikeId).onStart { emit(false) }, stage) { hasLink, current ->
            HikeLinkState(isOffered = true, hasLink = hasLink, stage = current)
        }.stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), HikeLinkState(isOffered = true))

    override fun share(placeName: (TrailPoint) -> String) {
        if (stage.value.isBusy) return
        stage.value = HikeLinkStage.Creating
        scope.launch {
            stage.value = when (val share = links.share(hikeId, placeName)) {
                is HikeLinkShare.Shared -> HikeLinkStage.Ready(share.url, share.title)
                is HikeLinkShare.Failed -> HikeLinkStage.ShareFailed(share.failure)
            }
        }
    }

    override fun onShareSheetOpened(opened: Boolean) {
        if (stage.value !is HikeLinkStage.Ready) return
        stage.value =
            if (opened) HikeLinkStage.Idle else HikeLinkStage.ShareFailed(HikeLinkFailure.UNAVAILABLE)
    }

    override fun askToStop() {
        if (!stage.value.isBusy) stage.value = HikeLinkStage.ConfirmingStop
    }

    override fun stop() {
        if (stage.value != HikeLinkStage.ConfirmingStop) return
        stage.value = HikeLinkStage.Stopping
        scope.launch {
            stage.value = if (links.stop(hikeId) == null) HikeLinkStage.Idle else HikeLinkStage.StopFailed
        }
    }

    override fun dismiss() {
        if (!stage.value.isBusy) stage.value = HikeLinkStage.Idle
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

/** What the *Share* menu asks of a hike's link. */
interface HikeLinkActions {
    /** Makes a link, with each place named by [placeName] as the hike's screen names it. */
    fun share(placeName: (TrailPoint) -> String)

    /** Android's share sheet came up with the link, or could not. */
    fun onShareSheetOpened(opened: Boolean)

    fun askToStop()

    fun stop()

    /** The hiker closed the question, or the message saying what went wrong. */
    fun dismiss()

    /** Does nothing. */
    object None : HikeLinkActions {
        override fun share(placeName: (TrailPoint) -> String) = Unit

        override fun onShareSheetOpened(opened: Boolean) = Unit

        override fun askToStop() = Unit

        override fun stop() = Unit

        override fun dismiss() = Unit
    }
}

/**
 * What a hike's screen needs for its link: the state, read only where it is drawn, and what the
 * hiker can do.
 */
@Stable
class HikeLinkControl(val state: StateFlow<HikeLinkState>, val actions: HikeLinkActions) {
    companion object {
        /** No link: what a screen shows when nothing feeds it one. */
        val None = HikeLinkControl(MutableStateFlow(HikeLinkState()), HikeLinkActions.None)
    }
}
