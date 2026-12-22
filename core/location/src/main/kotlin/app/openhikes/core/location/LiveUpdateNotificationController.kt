package app.openhikes.core.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LiveUpdateArbiter
import app.openhikes.core.model.LiveUpdateDecision
import app.openhikes.core.model.LiveUpdateKind
import app.openhikes.core.model.LiveUpdatePayload
import app.openhikes.core.model.LiveUpdateRunState
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.EnumMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Seam for posting and cancelling platform Live Update notifications without binding tests
 * directly to [NotificationManagerCompat].
 */
interface NotificationPoster {
    fun canPostPromotedNotifications(): Boolean

    fun post(notificationId: Int, notification: Notification)

    fun cancel(notificationId: Int)

    /** Whether [notificationId] is in the shade; `false` when that is not known. */
    fun isShowing(notificationId: Int): Boolean = false
}

@Singleton
internal class AndroidNotificationPoster @Inject constructor(@ApplicationContext private val context: Context) :
    NotificationPoster {
    private val manager: NotificationManagerCompat = NotificationManagerCompat.from(context)

    override fun canPostPromotedNotifications(): Boolean = manager.canPostPromotedNotifications()

    @SuppressLint("MissingPermission")
    override fun post(notificationId: Int, notification: Notification) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted || !manager.areNotificationsEnabled()) return
        manager.notify(notificationId, notification)
    }

    override fun cancel(notificationId: Int) {
        manager.cancel(notificationId)
    }

    override fun isShowing(notificationId: Int): Boolean =
        manager.activeNotifications.any { it.id == notificationId && it.tag == null }
}

/**
 * Mediates Live Update precedence, throttling, and preference toggling across live recording
 * and trail-following notifications.
 *
 * It alone posts, posts again, and cancels the ongoing notification, each under [lock] together with
 * the state it reads: an ending that lands while the notification is being posted again waits, and
 * then takes it down, so progress and controls never come back for an outing that is over.
 */
@Singleton
class LiveUpdateNotificationController @Inject constructor(
    private val builder: RecordingNotificationBuilder,
    private val poster: NotificationPoster,
    private val clock: OpenHikesClock
) {
    private val lock = Any()
    private val arbiter = LiveUpdateArbiter()
    private var liveUpdatesEnabled: Boolean = true
    private var distanceUnit: DistanceUnit = DistanceUnit.METRIC
    private var lastDisplayedPayload: LiveUpdatePayload? = null
    private var latestRecordingPayload: LiveUpdatePayload? = null
    private var latestFollowingPayload: LiveUpdatePayload? = null

    /** The wall clock ([wallClockAtBootMillis]) each outing's latest stopwatch start was read on. */
    private val stopwatchReadOn = EnumMap<LiveUpdateKind, Long>(LiveUpdateKind::class.java)

    /**
     * The outing that ended last. The foreground service can ask for its first notification just
     * after its outing ended; what it is given then must not count as an outing under way.
     */
    private var lastEndedSessionId: String? = null

    fun buildInitialFollowingForegroundNotification(fallbackPayload: LiveUpdatePayload): Notification {
        val normalized = fallbackPayload.copy(kind = LiveUpdateKind.FOLLOWING)
        return synchronized(lock) {
            val existing = latestRecordingPayload
                ?: latestFollowingPayload?.takeIf { it.sessionId == normalized.sessionId }
            if (existing != null) {
                lastDisplayedPayload = existing
            } else if (normalized.sessionId != lastEndedSessionId) {
                keep(normalized)
                lastDisplayedPayload = normalized
                arbiter.submit(normalized, clock.monotonicMillis())
            }
            render(existing ?: normalized)
        }
    }

    /**
     * The notification the service starts with for a recording. Without a [fallbackPayload] none is
     * under way (its start was refused before the service came up): the service, about to stop,
     * still has to show something, but that is not kept as an outing.
     */
    fun buildInitialForegroundNotification(
        title: String,
        sessionId: String = LiveUpdatePayload.PENDING_SESSION_ID,
        fallbackPayload: LiveUpdatePayload? = null
    ): Notification = synchronized(lock) {
        val existing = latestRecordingPayload?.takeIf { it.sessionId == sessionId }
            ?: lastDisplayedPayload?.takeIf {
                it.kind == LiveUpdateKind.RECORDING && it.sessionId == sessionId
            }
        val initial = fallbackPayload?.copy(kind = LiveUpdateKind.RECORDING)
        if (existing != null) {
            lastDisplayedPayload = existing
        } else if (initial != null && initial.sessionId != lastEndedSessionId) {
            keep(initial)
            lastDisplayedPayload = initial
            arbiter.submit(initial, clock.monotonicMillis())
        }
        render(
            existing ?: initial ?: LiveUpdatePayload(
                kind = LiveUpdateKind.RECORDING,
                sessionId = sessionId,
                title = title,
                runState = LiveUpdateRunState.FINDING_GPS,
                distanceMeters = 0.0
            )
        )
    }

    fun onRecordingUpdate(payload: LiveUpdatePayload) {
        submit(payload.copy(kind = LiveUpdateKind.RECORDING))
    }

    fun onFollowingUpdate(payload: LiveUpdatePayload) {
        submit(payload.copy(kind = LiveUpdateKind.FOLLOWING))
    }

    fun onPreferencesChanged(liveUpdatesEnabled: Boolean, distanceUnit: DistanceUnit) = synchronized(lock) {
        val changed = this.liveUpdatesEnabled != liveUpdatesEnabled || this.distanceUnit != distanceUnit
        this.liveUpdatesEnabled = liveUpdatesEnabled
        this.distanceUnit = distanceUnit
        if (changed) postDisplayed()
    }

    /**
     * Shows the running outing's notification when notifications are allowed and it is not in the
     * shade: Android dropped it while they were not, and the next update may be a while off for a
     * hiker at rest. What the shade holds decides, not what was posted, so it makes no difference
     * how or when the hiker allowed them, or whether the app's screen was closed in between.
     */
    fun onNotificationsAllowed() = synchronized(lock) {
        if (lastDisplayedPayload != null && !poster.isShowing(RecordingNotificationBuilder.NOTIFICATION_ID)) {
            postDisplayed()
        }
    }

    /**
     * The wall clock was changed: the stopwatch of an outing under way is posted again from its
     * start as the clock tells it now, without waiting for a fix, which a hiker at rest may not get
     * for a while. A fix that came first has put it right already, and nothing is posted.
     */
    internal fun onWallClockChanged() = synchronized(lock) {
        for (payload in listOfNotNull(latestRecordingPayload, latestFollowingPayload)) {
            val shift = stopwatchReadOn[payload.kind]?.let(clock::wallClockShiftSince) ?: 0L
            if (shift != 0L) submit(payload.copy(timerStartEpochMillis = payload.timerStartEpochMillis?.plus(shift)))
        }
    }

    fun endRecording() {
        end(LiveUpdateKind.RECORDING)
    }

    fun endFollowing() {
        end(LiveUpdateKind.FOLLOWING)
    }

    private fun submit(payload: LiveUpdatePayload) = synchronized(lock) {
        if (payload.sessionId == lastEndedSessionId) lastEndedSessionId = null
        keep(payload)
        if (arbiter.submit(payload, clock.monotonicMillis()) == LiveUpdateDecision.POST_IMMEDIATE) {
            lastDisplayedPayload = payload
            postDisplayed()
        }
    }

    /** Called holding [lock]. */
    private fun keep(payload: LiveUpdatePayload) {
        if (payload.kind == LiveUpdateKind.RECORDING) {
            latestRecordingPayload = payload
        } else {
            latestFollowingPayload = payload
        }
        stopwatchReadOn[payload.kind] = clock.wallClockAtBootMillis()
    }

    private fun end(kind: LiveUpdateKind) = synchronized(lock) {
        if (kind == LiveUpdateKind.RECORDING) {
            latestRecordingPayload?.let { lastEndedSessionId = it.sessionId }
            latestRecordingPayload = null
        } else {
            latestFollowingPayload?.let { lastEndedSessionId = it.sessionId }
            latestFollowingPayload = null
        }
        val restored = arbiter.end(kind, clock.monotonicMillis())
        // The other kind's notification, when that is the one on show, stays the one on show.
        if (lastDisplayedPayload?.kind == kind) lastDisplayedPayload = restored
        if (restored != null) {
            postDisplayed()
        } else if (arbiter.activeKind == null) {
            poster.cancel(RecordingNotificationBuilder.NOTIFICATION_ID)
        }
    }

    /** Called holding [lock], as is [render]. */
    private fun postDisplayed() {
        val payload = lastDisplayedPayload ?: return
        poster.post(RecordingNotificationBuilder.NOTIFICATION_ID, render(payload))
    }

    private fun render(payload: LiveUpdatePayload): Notification = builder.build(
        payload = payload,
        distanceUnit = distanceUnit,
        requestPromoted = liveUpdatesEnabled && poster.canPostPromotedNotifications()
    )
}
