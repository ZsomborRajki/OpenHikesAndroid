package app.openhikes.core.model

import java.util.UUID

/**
 * Coordinates proposal, commitment, expiry, and refused-post retraction for the three once-only
 * hike warnings ([HikeReminderKind.LEFT_THE_TRAIL], [HikeReminderKind.AFTER_DARK], and
 * [HikeReminderKind.PAUSE_RECORDING]), plus a parallel permission-free [OffTrailWatch] for the
 * in-app off-trail question.
 */
class HikeWarningState(private val idGenerator: () -> String = { UUID.randomUUID().toString() }) {
    private sealed interface ReportedWatch {
        data class OffTrail(val watch: OffTrailWatch) : ReportedWatch

        data class Dusk(val watch: DuskWatch) : ReportedWatch

        data class Stillness(val watch: StillnessWatch) : ReportedWatch
    }

    private data class PendingWarning(
        val id: String,
        val watch: ReportedWatch,
        val reminder: HikeReminder,
        val expiresAtEpochMillis: Long?
    )

    private data class SpentWarning(val proposal: PendingWarning, val isProposed: Boolean = true)

    private var offTrail = OffTrailWatch()
    private var offTrailQuestion = OffTrailWatch()
    private var dusk = DuskWatch()
    private var stillness = StillnessWatch()
    private val pendingWarnings = LinkedHashMap<HikeReminderKind, PendingWarning>()
    private val spent = LinkedHashMap<HikeReminderKind, SpentWarning>()

    /** The notification may still be in flight when the phone stores the next checkpoint. */
    var delivered = WalkWarnings()
        private set

    fun restoreWalk(saved: WalkWarnings) {
        stopFollowing()
        delivered = saved
        dusk = DuskWatch(hasReported = saved.afterDark)
        // The departure already qualified. Rejoining still resets it at the usual distance.
        if (saved.offTrail) offTrail = OffTrailWatch(departedAtEpochMillis = 0L, hasReported = true)
    }

    /** Ignore a late post for another walk or a departure that has ended in the meantime. */
    fun confirmDelivery(kind: HikeReminderKind, id: String) {
        if (spent[kind]?.proposal?.id != id) return
        delivered = when (kind) {
            HikeReminderKind.AFTER_DARK -> delivered.copy(afterDark = true)
            HikeReminderKind.LEFT_THE_TRAIL -> delivered.copy(offTrail = true)
            else -> delivered
        }
    }

    val isOffTrail: Boolean
        get() = offTrail.isOffTrail

    val pending: List<Pair<HikeReminderKind, String>>
        get() = HikeReminderKind.entries.mapNotNull { kind ->
            pendingWarnings[kind]?.let { kind to it.id }
        }

    fun pendingId(kind: HikeReminderKind): String? = pendingWarnings[kind]?.id

    fun observeStillness(isStationary: Boolean, atEpochMillis: Long): Boolean {
        val (reported, fired) = stillness.observe(isStationary, atEpochMillis)
        if (!fired) {
            stillness = reported
            pendingWarnings.remove(HikeReminderKind.PAUSE_RECORDING)
            if (!isStationary) spent.remove(HikeReminderKind.PAUSE_RECORDING)
            return false
        }
        prepare(
            reminder = HikeReminder(
                kind = HikeReminderKind.PAUSE_RECORDING,
                payload = HikeReminderPayload.PauseRecording(HikeReminderPolicy.STILL_FOR_MILLIS)
            ),
            watch = ReportedWatch.Stillness(reported)
        )
        return true
    }

    /**
     * Evaluates the independent permission-free off-trail watch that drives the in-app prompt.
     */
    fun observeDeparture(offRouteMeters: Double?, atEpochMillis: Long): Boolean {
        val (next, fired) = offTrailQuestion.observe(offRouteMeters, atEpochMillis)
        offTrailQuestion = next
        return fired
    }

    fun observeOffTrail(offRouteMeters: Double?, hikeId: HikeId?, trailTitle: String, atEpochMillis: Long): Boolean {
        if (offRouteMeters == null || !offRouteMeters.isFinite()) return false
        val (reported, fired) = offTrail.observe(offRouteMeters, atEpochMillis)
        if (fired) {
            // Said only once it is posted, but earned from here on, whatever drops the proposal.
            offTrail = reported.retractReport()
            prepare(
                reminder = HikeReminder(
                    kind = HikeReminderKind.LEFT_THE_TRAIL,
                    payload = HikeReminderPayload.LeftTheTrail(
                        hikeId = hikeId,
                        trailTitle = trailTitle,
                        offRouteMeters = offRouteMeters
                    )
                ),
                watch = ReportedWatch.OffTrail(reported)
            )
        } else {
            offTrail = reported
            if (!reported.isOffTrail) {
                spent.remove(HikeReminderKind.LEFT_THE_TRAIL)
                if (delivered.offTrail) delivered = delivered.copy(offTrail = false)
            }
            val existing = pendingWarnings[HikeReminderKind.LEFT_THE_TRAIL]
            if (reported.isOffTrail && existing != null) {
                prepare(
                    reminder = HikeReminder(
                        kind = HikeReminderKind.LEFT_THE_TRAIL,
                        payload = HikeReminderPayload.LeftTheTrail(
                            hikeId = hikeId,
                            trailTitle = trailTitle,
                            offRouteMeters = offRouteMeters
                        )
                    ),
                    watch = existing.watch
                )
            } else {
                pendingWarnings.remove(HikeReminderKind.LEFT_THE_TRAIL)
            }
        }
        return fired
    }

    fun estimateFinish(
        finishAtEpochMillis: Long,
        civilDuskEpochMillis: Long?,
        hikeId: HikeId?,
        trailTitle: String,
        atEpochMillis: Long
    ): Boolean {
        val (reported, fired) = dusk.observe(finishAtEpochMillis, civilDuskEpochMillis, atEpochMillis)
        if (!fired || civilDuskEpochMillis == null) {
            pendingWarnings.remove(HikeReminderKind.AFTER_DARK)
            if (!DuskWatch.endsAfterDusk(finishAtEpochMillis, civilDuskEpochMillis, atEpochMillis)) {
                spent[HikeReminderKind.AFTER_DARK]?.let { existing ->
                    spent[HikeReminderKind.AFTER_DARK] = existing.copy(isProposed = false)
                }
            }
            return false
        }
        prepare(
            reminder = HikeReminder(
                kind = HikeReminderKind.AFTER_DARK,
                payload = HikeReminderPayload.AfterDark(
                    hikeId = hikeId,
                    trailTitle = trailTitle,
                    finishAtEpochMillis = finishAtEpochMillis,
                    civilDuskEpochMillis = civilDuskEpochMillis
                )
            ),
            watch = ReportedWatch.Dusk(reported),
            expiresAtEpochMillis = civilDuskEpochMillis
        )
        return true
    }

    /**
     * Atomically consumes proposal [id] for [kind], commits its underlying watch, and returns the
     * reminder to post, or `null` when superseded or expired.
     */
    fun take(kind: HikeReminderKind, id: String, atEpochMillis: Long): HikeReminder? {
        val warning = pendingWarnings[kind]?.takeIf { it.id == id } ?: return null
        pendingWarnings.remove(kind)
        val expiresAt = warning.expiresAtEpochMillis
        val expired = expiresAt != null && atEpochMillis >= expiresAt
        return if (expired) {
            null
        } else {
            when (val reported = warning.watch) {
                is ReportedWatch.OffTrail -> offTrail = reported.watch
                is ReportedWatch.Dusk -> dusk = reported.watch
                is ReportedWatch.Stillness -> stillness = reported.watch
            }
            spent[kind] = SpentWarning(proposal = warning, isProposed = true)
            warning.reminder
        }
    }

    /**
     * Rolls back [take] after a refused notification post while the condition still holds, so
     * either a later eligible observation or foreground authorization check can retry it.
     */
    fun retract(kind: HikeReminderKind, id: String) {
        val taken = spent[kind]?.takeIf { it.proposal.id == id } ?: return
        spent.remove(kind)
        val retracted = when (kind) {
            HikeReminderKind.LEFT_THE_TRAIL -> {
                offTrail = offTrail.retractReport()
                true
            }
            HikeReminderKind.AFTER_DARK -> {
                dusk = dusk.retractReport()
                true
            }
            HikeReminderKind.PAUSE_RECORDING -> {
                stillness = stillness.retractReport()
                true
            }
            HikeReminderKind.LONG_AUTO_PAUSE,
            HikeReminderKind.RESUME_RECORDING,
            HikeReminderKind.RESUME_WALK -> false
        }
        if (retracted && taken.isProposed && pendingWarnings[kind] == null) {
            pendingWarnings[kind] = taken.proposal
        }
    }

    fun resetRecording() {
        stillness = StillnessWatch()
        pendingWarnings.remove(HikeReminderKind.PAUSE_RECORDING)
        spent.remove(HikeReminderKind.PAUSE_RECORDING)
    }

    /**
     * The walk is not watched for now: it is paused, waits for Location, or Hike Reminders are off.
     * A departure that has earned its warning keeps its dwell, so the next far fix says it.
     */
    fun cancelWalkWarnings() {
        offTrail = offTrail.restartDwell()
        offTrailQuestion = offTrailQuestion.restartDwell()
        pendingWarnings.remove(HikeReminderKind.LEFT_THE_TRAIL)
        pendingWarnings.remove(HikeReminderKind.AFTER_DARK)
        spent[HikeReminderKind.LEFT_THE_TRAIL]?.let {
            spent[HikeReminderKind.LEFT_THE_TRAIL] = it.copy(isProposed = false)
        }
        spent[HikeReminderKind.AFTER_DARK]?.let {
            spent[HikeReminderKind.AFTER_DARK] = it.copy(isProposed = false)
        }
    }

    /** A warning not posted yet, or whose post may still be refused, names the trail as it is called now. */
    fun renameTrail(trailTitle: String) {
        pendingWarnings.replaceAll { _, warning -> warning.naming(trailTitle) }
        spent.replaceAll { _, warning -> warning.copy(proposal = warning.proposal.naming(trailTitle)) }
    }

    private fun PendingWarning.naming(trailTitle: String): PendingWarning = when (val payload = reminder.payload) {
        is HikeReminderPayload.LeftTheTrail -> copy(
            reminder = reminder.copy(payload = payload.copy(trailTitle = trailTitle))
        )
        is HikeReminderPayload.AfterDark -> copy(
            reminder = reminder.copy(payload = payload.copy(trailTitle = trailTitle))
        )
        else -> this
    }

    fun stopFollowing() {
        delivered = WalkWarnings()
        offTrail = offTrail.reset()
        offTrailQuestion = offTrailQuestion.reset()
        dusk = dusk.reset()
        spent.remove(HikeReminderKind.LEFT_THE_TRAIL)
        spent.remove(HikeReminderKind.AFTER_DARK)
        cancelWalkWarnings()
    }

    private fun prepare(reminder: HikeReminder, watch: ReportedWatch, expiresAtEpochMillis: Long? = null) {
        val existingId = pendingWarnings[reminder.kind]?.id ?: idGenerator()
        pendingWarnings[reminder.kind] = PendingWarning(
            id = existingId,
            watch = watch,
            reminder = reminder,
            expiresAtEpochMillis = expiresAtEpochMillis
        )
    }
}
