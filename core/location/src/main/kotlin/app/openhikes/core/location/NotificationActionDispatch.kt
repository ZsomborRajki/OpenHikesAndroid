package app.openhikes.core.location

import android.content.Intent
import android.net.Uri
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LiveUpdateActionTarget

/** Names the outing in both the extras and the identity of a notification or tile pending intent. */
fun Intent.withOutingTarget(target: LiveUpdateActionTarget): Intent =
    NotificationActionDispatch.writeTarget(this, target)

/**
 * How a notification action (Pause, Resume, Not Now) names the outing it was shown for, and what
 * delivering it does.
 *
 * [RecordingNotificationBuilder] writes the outing into the action's intent twice: as the intent's
 * data, so two outings never share one immutable `PendingIntent` (`FLAG_UPDATE_CURRENT` would
 * otherwise rewrite the earlier outing's extras), and as extras the service reads back. [perform]
 * hands the named outing to its own engine's checked operation, which acts only if that exact
 * outing is still the one under way when it holds the engine lock. A stale, missing, or
 * mismatched name does nothing, and an action never falls back to another engine's outing.
 */
internal object NotificationActionDispatch {
    private const val URI_SCHEME = "openhikes-notification-action"

    fun isTargetedAction(action: String?): Boolean = action == RecordingForegroundService.ACTION_PAUSE ||
        action == RecordingForegroundService.ACTION_RESUME ||
        action == RecordingForegroundService.ACTION_DISMISS_ARRIVAL

    fun writeTarget(intent: Intent, target: LiveUpdateActionTarget): Intent = intent.apply {
        data = uriOf(target)
        when (target) {
            is LiveUpdateActionTarget.Recording -> {
                putExtra(RecordingForegroundService.EXTRA_TARGET_KIND, RecordingForegroundService.TARGET_KIND_RECORDING)
                putExtra(RecordingForegroundService.EXTRA_RECORDING_SESSION_ID, target.sessionId)
            }
            is LiveUpdateActionTarget.Walk -> {
                putExtra(RecordingForegroundService.EXTRA_TARGET_KIND, RecordingForegroundService.TARGET_KIND_WALK)
                putExtra(RecordingForegroundService.EXTRA_WALK_HIKE_ID, target.hikeId.value)
                putExtra(RecordingForegroundService.EXTRA_WALK_STARTED_AT_EPOCH_MILLIS, target.startedAtEpochMillis)
                putExtra(RecordingForegroundService.EXTRA_WALK_ID, target.walkId)
            }
            is LiveUpdateActionTarget.Arrival -> {
                putExtra(RecordingForegroundService.EXTRA_TARGET_KIND, RecordingForegroundService.TARGET_KIND_ARRIVAL)
                putExtra(RecordingForegroundService.EXTRA_ARRIVAL_HIKE_ID, target.hikeId.value)
                putExtra(RecordingForegroundService.EXTRA_ARRIVAL_ID, target.arrivalId)
            }
        }
    }

    fun readTarget(intent: Intent): LiveUpdateActionTarget? = when (
        intent.getStringExtra(RecordingForegroundService.EXTRA_TARGET_KIND)
    ) {
        RecordingForegroundService.TARGET_KIND_RECORDING ->
            intent.nonBlank(RecordingForegroundService.EXTRA_RECORDING_SESSION_ID)
                ?.let(LiveUpdateActionTarget::Recording)
        RecordingForegroundService.TARGET_KIND_WALK -> {
            val hikeId = intent.nonBlank(RecordingForegroundService.EXTRA_WALK_HIKE_ID)
            val walkId = intent.nonBlank(RecordingForegroundService.EXTRA_WALK_ID)
            if (
                hikeId != null &&
                walkId != null &&
                intent.hasExtra(RecordingForegroundService.EXTRA_WALK_STARTED_AT_EPOCH_MILLIS)
            ) {
                LiveUpdateActionTarget.Walk(
                    hikeId = HikeId(hikeId),
                    startedAtEpochMillis = intent.getLongExtra(
                        RecordingForegroundService.EXTRA_WALK_STARTED_AT_EPOCH_MILLIS,
                        0L
                    ),
                    walkId = walkId
                )
            } else {
                null
            }
        }
        RecordingForegroundService.TARGET_KIND_ARRIVAL -> {
            val hikeId = intent.nonBlank(RecordingForegroundService.EXTRA_ARRIVAL_HIKE_ID)
            val arrivalId = intent.nonBlank(RecordingForegroundService.EXTRA_ARRIVAL_ID)
            if (hikeId != null && arrivalId != null) LiveUpdateActionTarget.Arrival(HikeId(hikeId), arrivalId) else null
        }
        else -> null
    }

    /** Runs [action] against the outing [target] names, if it is still that outing; otherwise nothing. */
    suspend fun perform(
        action: String?,
        target: LiveUpdateActionTarget?,
        recordingController: RecordingController,
        trailWalkController: TrailWalkController
    ) {
        when (action) {
            RecordingForegroundService.ACTION_PAUSE -> when (target) {
                is LiveUpdateActionTarget.Recording -> recordingController.pause(expectedSessionId = target.sessionId)
                is LiveUpdateActionTarget.Walk -> trailWalkController.pause(target.walkKey, target.walkId)
                is LiveUpdateActionTarget.Arrival,
                null -> Unit
            }
            RecordingForegroundService.ACTION_RESUME -> when (target) {
                is LiveUpdateActionTarget.Recording -> recordingController.resume(expectedSessionId = target.sessionId)
                is LiveUpdateActionTarget.Walk -> trailWalkController.resume(target.walkKey, target.walkId)
                is LiveUpdateActionTarget.Arrival,
                null -> Unit
            }
            RecordingForegroundService.ACTION_DISMISS_ARRIVAL -> if (target is LiveUpdateActionTarget.Arrival) {
                trailWalkController.dismissArrival(expectedHikeId = target.hikeId, expectedArrivalId = target.arrivalId)
            }
        }
    }

    private fun uriOf(target: LiveUpdateActionTarget): Uri {
        val builder = Uri.Builder().scheme(URI_SCHEME)
        when (target) {
            is LiveUpdateActionTarget.Recording ->
                builder
                    .authority(RecordingForegroundService.TARGET_KIND_RECORDING)
                    .appendPath(target.sessionId)
            is LiveUpdateActionTarget.Walk ->
                builder
                    .authority(RecordingForegroundService.TARGET_KIND_WALK)
                    .appendPath(target.hikeId.value)
                    .appendPath(target.startedAtEpochMillis.toString())
                    .appendPath(target.walkId)
            is LiveUpdateActionTarget.Arrival ->
                builder
                    .authority(RecordingForegroundService.TARGET_KIND_ARRIVAL)
                    .appendPath(target.hikeId.value)
                    .appendPath(target.arrivalId)
        }
        return builder.build()
    }

    private fun Intent.nonBlank(name: String): String? = getStringExtra(name)?.takeIf { it.isNotBlank() }
}
