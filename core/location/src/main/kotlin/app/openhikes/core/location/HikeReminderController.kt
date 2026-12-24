package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.HikeClock
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminder
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.HikeReminderPayload
import app.openhikes.core.model.HikeReminderPolicy
import app.openhikes.core.model.HikeWarningState
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.PausedMovementWatch
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.UserSettings
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Single authority deciding when hike reminders and safety warnings are owed across both
 * live recording and trail following.
 *
 * Enforces recording-over-walk precedence, switch and permission reconciliation, FIFO notification
 * ordering, and refused-post refund/retraction.
 */
@Suppress("TooManyFunctions")
interface HikeReminderController {
    val isWatchingPausedRecording: Boolean
    val isWatchingPausedWalk: Boolean

    var hasActiveRecording: () -> Boolean

    /** The recording under way, which a reminder about it names so its button acts on no other. */
    var activeRecordingId: () -> String?
    var onPausedRecordingWatchEnded: () -> Unit
    var onPausedWalkWatchEnded: () -> Unit
    var onOffTrailQuestionChanged: (Boolean) -> Unit

    fun recordingDidPause(anchor: GeoCoordinate?, pausedAtEpochMillis: Long): Boolean

    fun recordingObserved(fix: LocationFix)

    fun recordingObservedStillness(isStationary: Boolean, atEpochMillis: Long)

    fun recordingDidResume()

    fun recordingDidEnd()

    /**
     * Nothing can watch the recording for movement or stillness now, though it is not over: it broke
     * off, or Android refused the service. A reminder to resume it that is already up stays.
     */
    fun recordingCannotBeWatched()

    fun recordingDidAutoPause(stoppedAtEpochMillis: Long)

    /** No Auto-Pause goes on, whether this process began it or an ended one did, whose alarm may still wait. */
    fun recordingAutoPauseDidEnd()

    /**
     * The [AutoPauseReminderAlarm] set for [pause] rang: reminds of it if it still goes on. Once this
     * process has been told how its recording stands, it knows. Until then [lastedOnDiskMillis] does,
     * from what an ended process left: how long the pause has gone on, or `null` if it is over.
     */
    suspend fun autoPauseReminderIsDue(pause: RecordingAutoPause, lastedOnDiskMillis: suspend () -> Long?)

    fun walkDidPause(
        hikeId: HikeId?,
        trailTitle: String,
        anchorDistanceMeters: Double,
        pausedAtEpochMillis: Long,
        walk: LiveUpdateActionTarget.Walk? = null
    )

    fun walkObservedPausedProgress(distanceAlongRouteMeters: Double, atEpochMillis: Long)

    fun walkDidResumeOrEnd()

    /**
     * Nothing can watch the paused walk for movement now, though it is not over: Android refused the
     * service, or location. A reminder to resume it that is already up stays.
     */
    fun walkCannotBeWatched()

    /** The walk waits for Location to be switched on: warnings not posted yet are no longer owed. */
    fun walkDidLoseLocation()

    fun walkObservedOffTrail(
        offRouteMeters: Double?,
        hikeId: HikeId?,
        trailTitle: String,
        atEpochMillis: Long
    ): Boolean?

    fun walkFinishEstimated(
        finishAtEpochMillis: Long,
        civilDuskEpochMillis: Long?,
        hikeId: HikeId?,
        trailTitle: String,
        atEpochMillis: Long,
        timeZoneId: String? = null
    )

    fun walkDidStopFollowing()

    fun onAppForegrounded()

    suspend fun settle()
}

@Singleton
@Suppress("TooManyFunctions")
internal class DefaultHikeReminderController @Inject constructor(
    private val notifier: HikeReminderNotifier,
    private val userSettingsRepository: UserSettingsRepository,
    private val clock: HikeClock,
    @ApplicationScope private val applicationScope: CoroutineScope,
    private val autoPauseAlarm: AutoPauseReminderAlarm = AutoPauseReminderAlarm.None
) : HikeReminderController {
    private data class PausedRecording(
        val id: String = UUID.randomUUID().toString(),
        val sessionId: String?,
        val anchor: GeoCoordinate,
        val pausedAtEpochMillis: Long,
        val watch: PausedMovementWatch = PausedMovementWatch()
    )

    private data class PausedWalk(
        val id: String = UUID.randomUUID().toString(),
        val hikeId: HikeId?,
        val trailTitle: String,
        val anchorDistanceMeters: Double,
        val pausedAtEpochMillis: Long,
        val walk: LiveUpdateActionTarget.Walk?,
        val watch: PausedMovementWatch = PausedMovementWatch()
    )

    private data class ResumeAttempt(val kind: HikeReminderKind, val pauseId: String)

    private data class TakenResume(val reminder: HikeReminder, val spending: PausedMovementWatch.Spending)

    private data class ReconcileSnapshot(
        val watchedRecordingId: String?,
        val watchedWalkId: String?,
        val pendingWarnings: List<Pair<HikeReminderKind, String>>,
        val heldBackResumes: List<ResumeAttempt>
    ) {
        val isEmpty: Boolean
            get() = watchedRecordingId == null &&
                watchedWalkId == null &&
                pendingWarnings.isEmpty() &&
                heldBackResumes.isEmpty()
    }

    private val stateLock = Any()
    private val notificationQueue = SerialTaskQueue(applicationScope)

    @Volatile
    override var hasActiveRecording: () -> Boolean = { false }

    @Volatile
    override var activeRecordingId: () -> String? = { null }

    @Volatile
    override var onPausedRecordingWatchEnded: () -> Unit = {}

    @Volatile
    override var onPausedWalkWatchEnded: () -> Unit = {}

    @Volatile
    override var onOffTrailQuestionChanged: (Boolean) -> Unit = {}

    private var hasReceivedInitialSettings = false
    private var armedBeforeInitialSettings = false
    private var isEnabled = UserSettings.DEFAULT_HIKE_REMINDERS_ENABLED
    private var wasEnabled = UserSettings.DEFAULT_HIKE_REMINDERS_ENABLED
    private var distanceUnit = DistanceUnit.METRIC
    private var lastWalkTimeZoneId: String? = null

    private var pausedRecording: PausedRecording? = null
    private var pausedWalk: PausedWalk? = null
    private var autoPause: RecordingAutoPause? = null

    /** Whether [autoPause] is what there is to know; before that, an ended process may have left one. */
    private var isAutoPauseKnown = false
    private val warnings = HikeWarningState()
    private var postingWarning: Pair<HikeReminderKind, String>? = null
    private var postingResume: ResumeAttempt? = null

    override val isWatchingPausedRecording: Boolean
        get() = synchronized(stateLock) { pausedRecording != null }

    override val isWatchingPausedWalk: Boolean
        get() = synchronized(stateLock) { pausedWalk != null }

    init {
        applicationScope.launch {
            userSettingsRepository.userSettings.collect { settings ->
                applySettings(settings)
            }
        }
    }

    override fun recordingDidPause(anchor: GeoCoordinate?, pausedAtEpochMillis: Long): Boolean {
        val armed = synchronized(stateLock) {
            warnings.resetRecording()
            endAutoPauseLocked()
            enqueueWithdraw(HikeReminderKind.PAUSE_RECORDING)
            val validAnchor = anchor != null &&
                anchor.latitude.isFinite() &&
                anchor.longitude.isFinite() &&
                anchor.latitude in MIN_LATITUDE..MAX_LATITUDE &&
                anchor.longitude in MIN_LONGITUDE..MAX_LONGITUDE
            if (!isEnabled || !validAnchor) {
                pausedRecording = null
                false
            } else {
                if (!hasReceivedInitialSettings) armedBeforeInitialSettings = true
                pausedRecording = PausedRecording(
                    sessionId = activeRecordingId(),
                    anchor = anchor,
                    pausedAtEpochMillis = pausedAtEpochMillis
                )
                true
            }
        }
        if (armed) reconcileWithAuthorization()
        return armed
    }

    override fun recordingObserved(fix: LocationFix) {
        val attempt = synchronized(stateLock) {
            val paused = pausedRecording
            if (!isEnabled || paused == null || !isMeasurable(fix, paused.pausedAtEpochMillis)) {
                null
            } else {
                val moved = RouteGeometry.distanceMeters(paused.anchor, fix.coordinate)
                val (nextWatch, shouldRemind) = paused.watch.observe(moved, fix.timestampEpochMillis)
                pausedRecording = paused.copy(watch = nextWatch)
                if (shouldRemind) ResumeAttempt(HikeReminderKind.RESUME_RECORDING, paused.id) else null
            }
        }
        if (attempt != null) postResume(attempt)
    }

    override fun recordingObservedStillness(isStationary: Boolean, atEpochMillis: Long) {
        val shouldRemind = synchronized(stateLock) {
            if (!isEnabled) {
                false
            } else {
                if (!hasReceivedInitialSettings) armedBeforeInitialSettings = true
                val reminded = warnings.observeStillness(isStationary, atEpochMillis)
                if (!reminded && !isStationary) {
                    enqueueWithdraw(HikeReminderKind.PAUSE_RECORDING)
                }
                reminded
            }
        }
        if (shouldRemind) postWarning(HikeReminderKind.PAUSE_RECORDING)
    }

    override fun recordingDidResume() {
        synchronized(stateLock) {
            pausedRecording = null
            endAutoPauseLocked()
            enqueueWithdraw(HikeReminderKind.RESUME_RECORDING)
        }
    }

    override fun recordingDidEnd() {
        synchronized(stateLock) {
            recordingCannotBeWatched()
            enqueueWithdraw(HikeReminderKind.RESUME_RECORDING)
        }
    }

    override fun recordingCannotBeWatched() {
        synchronized(stateLock) {
            pausedRecording = null
            endAutoPauseLocked()
            warnings.resetRecording()
            enqueueWithdraw(HikeReminderKind.PAUSE_RECORDING)
        }
    }

    override fun recordingDidAutoPause(stoppedAtEpochMillis: Long) {
        val pause = synchronized(stateLock) {
            endAutoPauseLocked()
            val sessionId = activeRecordingId()
            if (!isEnabled || sessionId == null) {
                null
            } else {
                if (!hasReceivedInitialSettings) armedBeforeInitialSettings = true
                RecordingAutoPause(sessionId, stoppedAtEpochMillis).also { autoPause = it }
            }
        } ?: return

        notificationQueue.enqueue {
            if (!mayRemindOf(pause)) return@enqueue
            val lastedMillis = clock.nowEpochMillis() - stoppedAtEpochMillis
            if (lastedMillis >= HikeReminderPolicy.AUTO_PAUSED_FOR_MILLIS) {
                postLongAutoPause(HikeReminderPayload.LongAutoPause(lastedMillis))
            } else {
                val dueAtEpochMillis = stoppedAtEpochMillis + HikeReminderPolicy.AUTO_PAUSED_FOR_MILLIS
                autoPauseAlarm.schedule(pause, atElapsedMillis = clock.elapsedRealtimeAt(dueAtEpochMillis))
            }
        }
    }

    override fun recordingAutoPauseDidEnd() {
        synchronized(stateLock) { endAutoPauseLocked() }
    }

    override suspend fun autoPauseReminderIsDue(pause: RecordingAutoPause, lastedOnDiskMillis: suspend () -> Long?) {
        notificationQueue.enqueue {
            // A process begun for the alarm has not read the settings yet.
            if (!userSettingsRepository.userSettings.first().hikeRemindersEnabled) return@enqueue
            val isKnownHere = synchronized(stateLock) { isAutoPauseKnown }
            val lastedMillis = if (isKnownHere) {
                clock.nowEpochMillis() - pause.stoppedAtEpochMillis
            } else {
                lastedOnDiskMillis()
            }
            if (lastedMillis != null && mayRemindOf(pause, isLeftOnDisk = !isKnownHere)) {
                postLongAutoPause(
                    HikeReminderPayload.LongAutoPause(
                        pausedForMillis = lastedMillis.coerceAtLeast(HikeReminderPolicy.AUTO_PAUSED_FOR_MILLIS),
                        isUsingLocation = isKnownHere
                    )
                )
            }
        }.join()
    }

    private suspend fun postLongAutoPause(payload: HikeReminderPayload.LongAutoPause) {
        val unit = synchronized(stateLock) { distanceUnit }
        notifier.post(HikeReminder(kind = HikeReminderKind.LONG_AUTO_PAUSE, payload = payload), unit, null)
    }

    override fun walkDidPause(
        hikeId: HikeId?,
        trailTitle: String,
        anchorDistanceMeters: Double,
        pausedAtEpochMillis: Long,
        walk: LiveUpdateActionTarget.Walk?
    ) {
        val armed = synchronized(stateLock) {
            warnings.cancelWalkWarnings()
            if (!isEnabled || !anchorDistanceMeters.isFinite()) {
                pausedWalk = null
                false
            } else {
                if (!hasReceivedInitialSettings) armedBeforeInitialSettings = true
                pausedWalk = PausedWalk(
                    hikeId = hikeId,
                    trailTitle = trailTitle,
                    anchorDistanceMeters = anchorDistanceMeters,
                    pausedAtEpochMillis = pausedAtEpochMillis,
                    walk = walk
                )
                true
            }
        }
        if (armed) reconcileWithAuthorization()
    }

    override fun walkObservedPausedProgress(distanceAlongRouteMeters: Double, atEpochMillis: Long) {
        val recordingActive = hasActiveRecording()
        val attempt = synchronized(stateLock) {
            val paused = pausedWalk
            val invalid = !isEnabled ||
                !distanceAlongRouteMeters.isFinite() ||
                paused == null ||
                atEpochMillis < paused.pausedAtEpochMillis
            when {
                invalid -> null
                recordingActive -> {
                    pausedWalk = paused.copy(watch = paused.watch.dropOwedReminder())
                    null
                }
                else -> {
                    val moved = abs(distanceAlongRouteMeters - paused.anchorDistanceMeters)
                    val (nextWatch, shouldRemind) = paused.watch.observe(moved, atEpochMillis)
                    pausedWalk = paused.copy(watch = nextWatch)
                    if (shouldRemind) ResumeAttempt(HikeReminderKind.RESUME_WALK, paused.id) else null
                }
            }
        }
        if (attempt != null) postResume(attempt)
    }

    override fun walkDidResumeOrEnd() {
        synchronized(stateLock) {
            pausedWalk = null
            enqueueWithdraw(HikeReminderKind.RESUME_WALK)
        }
    }

    override fun walkCannotBeWatched() {
        synchronized(stateLock) { pausedWalk = null }
    }

    override fun walkDidLoseLocation() {
        synchronized(stateLock) { warnings.cancelWalkWarnings() }
    }

    override fun walkObservedOffTrail(
        offRouteMeters: Double?,
        hikeId: HikeId?,
        trailTitle: String,
        atEpochMillis: Long
    ): Boolean? {
        if (hasActiveRecording()) return null
        var questionUpdate: Boolean? = null
        val shouldRemind = synchronized(stateLock) {
            if (!isEnabled) {
                false
            } else {
                if (!hasReceivedInitialSettings) armedBeforeInitialSettings = true
                val wasOffTrail = warnings.isOffTrail
                val asksInApp = warnings.observeDeparture(offRouteMeters, atEpochMillis)
                val remind = warnings.observeOffTrail(offRouteMeters, hikeId, trailTitle, atEpochMillis)
                if (wasOffTrail && !warnings.isOffTrail) {
                    enqueueWithdraw(HikeReminderKind.LEFT_THE_TRAIL)
                    questionUpdate = false
                }
                if (asksInApp) {
                    questionUpdate = true
                }
                remind
            }
        }
        questionUpdate?.let { onOffTrailQuestionChanged(it) }
        if (shouldRemind) postWarning(HikeReminderKind.LEFT_THE_TRAIL)
        return questionUpdate
    }

    override fun walkFinishEstimated(
        finishAtEpochMillis: Long,
        civilDuskEpochMillis: Long?,
        hikeId: HikeId?,
        trailTitle: String,
        atEpochMillis: Long,
        timeZoneId: String?
    ) {
        if (hasActiveRecording()) return
        val shouldRemind = synchronized(stateLock) {
            if (!isEnabled) {
                false
            } else {
                if (!hasReceivedInitialSettings) armedBeforeInitialSettings = true
                if (civilDuskEpochMillis != null) lastWalkTimeZoneId = timeZoneId
                warnings.estimateFinish(
                    finishAtEpochMillis = finishAtEpochMillis,
                    civilDuskEpochMillis = civilDuskEpochMillis,
                    hikeId = hikeId,
                    trailTitle = trailTitle,
                    atEpochMillis = atEpochMillis
                )
            }
        }
        if (shouldRemind) postWarning(HikeReminderKind.AFTER_DARK)
    }

    override fun walkDidStopFollowing() {
        synchronized(stateLock) {
            warnings.stopFollowing()
            lastWalkTimeZoneId = null
            enqueueWithdraw(HikeReminderKind.LEFT_THE_TRAIL)
            enqueueWithdraw(HikeReminderKind.AFTER_DARK)
        }
    }

    override fun onAppForegrounded() {
        reconcileWithAuthorization()
    }

    override suspend fun settle() {
        notificationQueue.drain()
    }

    private fun applySettings(settings: UserSettings) {
        var sweepOffTrail = false
        var notifyRecordingWatchEnded = false
        var notifyWalkWatchEnded = false
        synchronized(stateLock) {
            distanceUnit = settings.distanceUnit
            val nextEnabled = settings.hikeRemindersEnabled
            val isInitial = !hasReceivedInitialSettings
            hasReceivedInitialSettings = true
            isEnabled = nextEnabled
            val turnedOff = !isInitial && wasEnabled && !nextEnabled
            val initialOffDisarm = isInitial && !nextEnabled && hasArmedWorkLocked()
            wasEnabled = nextEnabled
            armedBeforeInitialSettings = false
            if (turnedOff || initialOffDisarm) {
                val wasWatchingRecording = pausedRecording != null
                val wasWatchingWalk = pausedWalk != null
                pausedRecording = null
                pausedWalk = null
                autoPause = null
                warnings.resetRecording()
                if (initialOffDisarm) {
                    warnings.stopFollowing()
                } else {
                    warnings.cancelWalkWarnings()
                }
                for (kind in HikeReminderKind.entries) {
                    enqueueWithdraw(kind)
                }
                sweepOffTrail = true
                notifyRecordingWatchEnded = wasWatchingRecording
                notifyWalkWatchEnded = wasWatchingWalk
            }
        }
        if (sweepOffTrail) onOffTrailQuestionChanged(false)
        if (notifyRecordingWatchEnded) onPausedRecordingWatchEnded()
        if (notifyWalkWatchEnded) onPausedWalkWatchEnded()
    }

    private fun hasArmedWorkLocked(): Boolean = armedBeforeInitialSettings ||
        pausedRecording != null ||
        pausedWalk != null ||
        autoPause != null ||
        warnings.pending.isNotEmpty() ||
        warnings.isOffTrail ||
        postingWarning != null ||
        postingResume != null

    private fun postResume(attempt: ResumeAttempt) {
        notificationQueue.enqueue {
            if (!mayPostResume(attempt) || !notifier.canPost(attempt.kind)) return@enqueue
            postAuthorizedResume(attempt)
        }
    }

    private suspend fun postAuthorizedResume(attempt: ResumeAttempt) {
        val taken = synchronized(stateLock) {
            if (!mayPostResumeLocked(attempt)) {
                null
            } else {
                takeResumeLocked(attempt.kind)?.also { postingResume = attempt }
            }
        } ?: return
        val unit = synchronized(stateLock) { distanceUnit }
        val delivered = try {
            notifier.post(taken.reminder, unit, null)
        } finally {
            synchronized(stateLock) {
                if (postingResume == attempt) postingResume = null
            }
        }
        if (!delivered) {
            synchronized(stateLock) {
                refundLocked(taken.spending, attempt)
            }
        }
    }

    private fun postWarning(kind: HikeReminderKind) {
        val id = synchronized(stateLock) { warnings.pendingId(kind) } ?: return
        notificationQueue.enqueue {
            val stillValid = synchronized(stateLock) {
                mayPostWarningLocked(kind) && warnings.pendingId(kind) == id
            }
            if (!stillValid || !notifier.canPost(kind)) return@enqueue
            postAuthorizedWarning(kind, id)
        }
    }

    private suspend fun postAuthorizedWarning(kind: HikeReminderKind, id: String) {
        // Only a warning about dusk runs out, and dusk falls by the wall clock.
        val now = clock.wallEpochMillis()
        val pair = synchronized(stateLock) {
            if (!mayPostWarningLocked(kind)) {
                null
            } else {
                warnings.take(kind, id, now)?.let { reminder ->
                    postingWarning = kind to id
                    val named = if (kind == HikeReminderKind.PAUSE_RECORDING) {
                        reminder.copy(target = activeRecordingId()?.let(LiveUpdateActionTarget::Recording))
                    } else {
                        reminder
                    }
                    Triple(named, distanceUnit, lastWalkTimeZoneId)
                }
            }
        } ?: return
        val (reminder, unit, timeZoneId) = pair
        val delivered = try {
            notifier.post(reminder, unit, timeZoneId)
        } finally {
            synchronized(stateLock) {
                if (postingWarning == (kind to id)) postingWarning = null
            }
        }
        if (!delivered) {
            synchronized(stateLock) {
                warnings.retract(kind, id)
            }
        }
    }

    private fun reconcileWithAuthorization() {
        val snapshot = synchronized(stateLock) {
            ReconcileSnapshot(
                watchedRecordingId = pausedRecording?.id,
                watchedWalkId = pausedWalk?.id,
                pendingWarnings = warnings.pending + listOfNotNull(postingWarning),
                heldBackResumes = owedResumesLocked() + listOfNotNull(postingResume)
            ).takeUnless { it.isEmpty }
        } ?: return

        notificationQueue.enqueue {
            val permissionByKind = HashMap<HikeReminderKind, Boolean>()
            suspend fun allowed(kind: HikeReminderKind): Boolean =
                permissionByKind.getOrPut(kind) { notifier.canPost(kind) }

            for ((kind, id) in snapshot.pendingWarnings) {
                if (allowed(kind)) postAuthorizedWarning(kind, id)
            }
            for (attempt in snapshot.heldBackResumes) {
                if (allowed(attempt.kind)) postAuthorizedResume(attempt)
            }
            snapshot.watchedRecordingId?.let { watchedId ->
                if (!allowed(HikeReminderKind.RESUME_RECORDING)) dropPausedRecordingIfMatching(watchedId)
            }
            snapshot.watchedWalkId?.let { watchedId ->
                if (!allowed(HikeReminderKind.RESUME_WALK)) dropPausedWalkIfMatching(watchedId)
            }
        }
    }

    private fun dropPausedRecordingIfMatching(watchedId: String) {
        val cleared = synchronized(stateLock) {
            if (pausedRecording?.id == watchedId) {
                pausedRecording = null
                true
            } else {
                false
            }
        }
        if (cleared) onPausedRecordingWatchEnded()
    }

    private fun dropPausedWalkIfMatching(watchedId: String) {
        val cleared = synchronized(stateLock) {
            if (pausedWalk?.id == watchedId) {
                pausedWalk = null
                true
            } else {
                false
            }
        }
        if (cleared) onPausedWalkWatchEnded()
    }

    private fun enqueueWithdraw(kind: HikeReminderKind) {
        notificationQueue.enqueue {
            if (kind == HikeReminderKind.LONG_AUTO_PAUSE) autoPauseAlarm.cancel()
            notifier.withdraw(kind)
        }
    }

    private fun endAutoPauseLocked() {
        autoPause = null
        isAutoPauseKnown = true
        enqueueWithdraw(HikeReminderKind.LONG_AUTO_PAUSE)
    }

    /** The pause may end while Android is asked whether a notification may show, so it is looked at again. */
    private suspend fun mayRemindOf(pause: RecordingAutoPause, isLeftOnDisk: Boolean = false): Boolean =
        isOwedReminder(pause, isLeftOnDisk) &&
            notifier.canPost(HikeReminderKind.LONG_AUTO_PAUSE) &&
            isOwedReminder(pause, isLeftOnDisk)

    private fun isOwedReminder(pause: RecordingAutoPause, isLeftOnDisk: Boolean): Boolean = synchronized(stateLock) {
        val goesOn = if (isLeftOnDisk) !isAutoPauseKnown else autoPause == pause
        isEnabled && goesOn
    }

    private fun mayPostResume(attempt: ResumeAttempt): Boolean =
        synchronized(stateLock) { mayPostResumeLocked(attempt) }

    private fun mayPostResumeLocked(attempt: ResumeAttempt): Boolean = isEnabled &&
        owedResumesLocked().contains(attempt) &&
        (attempt.kind != HikeReminderKind.RESUME_WALK || !hasActiveRecording())

    private fun owedResumesLocked(): List<ResumeAttempt> = buildList {
        pausedRecording?.takeIf { it.watch.owedMeters != null }?.let {
            add(ResumeAttempt(HikeReminderKind.RESUME_RECORDING, it.id))
        }
        pausedWalk?.takeIf { it.watch.owedMeters != null }?.let {
            add(ResumeAttempt(HikeReminderKind.RESUME_WALK, it.id))
        }
    }

    private fun takeResumeLocked(kind: HikeReminderKind): TakenResume? {
        val now = clock.now().toEpochMilli()
        return when (kind) {
            HikeReminderKind.RESUME_RECORDING -> pausedRecording?.let { paused ->
                val (nextWatch, spending) = paused.watch.spend(now)
                spending?.let { receipt ->
                    pausedRecording = paused.copy(watch = nextWatch)
                    val reminder = HikeReminder(
                        kind = HikeReminderKind.RESUME_RECORDING,
                        payload = HikeReminderPayload.ResumeRecording(
                            movedMeters = receipt.meters,
                            pausedForMillis = (now - paused.pausedAtEpochMillis).coerceAtLeast(0L)
                        ),
                        target = paused.sessionId?.let(LiveUpdateActionTarget::Recording)
                    )
                    TakenResume(reminder, receipt)
                }
            }
            HikeReminderKind.RESUME_WALK -> pausedWalk?.let { paused ->
                val (nextWatch, spending) = paused.watch.spend(now)
                spending?.let { receipt ->
                    pausedWalk = paused.copy(watch = nextWatch)
                    val reminder = HikeReminder(
                        kind = HikeReminderKind.RESUME_WALK,
                        payload = HikeReminderPayload.ResumeWalk(
                            hikeId = paused.hikeId,
                            trailTitle = paused.trailTitle,
                            movedMeters = receipt.meters
                        ),
                        target = paused.walk
                    )
                    TakenResume(reminder, receipt)
                }
            }
            else -> null
        }
    }

    private fun refundLocked(spending: PausedMovementWatch.Spending, attempt: ResumeAttempt) {
        when (attempt.kind) {
            HikeReminderKind.RESUME_RECORDING -> {
                val paused = pausedRecording?.takeIf { it.id == attempt.pauseId } ?: return
                pausedRecording = paused.copy(watch = paused.watch.refund(spending))
            }
            HikeReminderKind.RESUME_WALK -> {
                val paused = pausedWalk?.takeIf { it.id == attempt.pauseId } ?: return
                pausedWalk = paused.copy(watch = paused.watch.refund(spending))
            }
            else -> Unit
        }
    }

    private fun mayPostWarningLocked(kind: HikeReminderKind): Boolean {
        if (!isEnabled) return false
        return when (kind) {
            HikeReminderKind.LEFT_THE_TRAIL,
            HikeReminderKind.AFTER_DARK -> pausedWalk == null && !hasActiveRecording()
            HikeReminderKind.PAUSE_RECORDING -> pausedRecording == null
            HikeReminderKind.LONG_AUTO_PAUSE,
            HikeReminderKind.RESUME_RECORDING,
            HikeReminderKind.RESUME_WALK -> false
        }
    }

    private fun isMeasurable(fix: LocationFix, pausedAtEpochMillis: Long): Boolean =
        fix.horizontalAccuracyMeters.isFinite() &&
            fix.horizontalAccuracyMeters > 0.0 &&
            fix.horizontalAccuracyMeters <= HikeReminderPolicy.MAXIMUM_FIX_ACCURACY_METERS &&
            fix.latitude.isFinite() &&
            fix.longitude.isFinite() &&
            fix.latitude in MIN_LATITUDE..MAX_LATITUDE &&
            fix.longitude in MIN_LONGITUDE..MAX_LONGITUDE &&
            fix.timestampEpochMillis >= pausedAtEpochMillis

    private companion object {
        const val MIN_LATITUDE = -90.0
        const val MAX_LATITUDE = 90.0
        const val MIN_LONGITUDE = -180.0
        const val MAX_LONGITUDE = 180.0
    }
}
