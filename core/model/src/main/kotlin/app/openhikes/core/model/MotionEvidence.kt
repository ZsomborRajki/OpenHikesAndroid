package app.openhikes.core.model

/**
 * Thresholds that turn the phone's step counter and significant-motion sensor into the motion
 * evidence [AutoPauseWatch] reads.
 *
 * @property onFootWindowMillis how far back counted steps make a walk. It is shorter than
 *   [AutoPausePolicy.motionLagSeconds], so a hiker who stops is no longer called on foot by the
 *   time Auto-Pause asks whether the stop was still throughout.
 * @property minimumOnFootSteps steps within [onFootWindowMillis] that make a walk: half a step a
 *   second, which the slowest climb keeps up and a hiker turning around at a viewpoint mostly
 *   does not. Fewer is no evidence either way.
 * @property maximumStepsPerSecond a count rising faster than this is no gait (a phone shaken in a
 *   pack or on a rough road), so the window says nothing.
 * @property stillWindowMillis how long the counter and the significant-motion sensor must both
 *   stay quiet, while listening, before the phone may be called still. The significant-motion
 *   sensor is a wake-up sensor that fires within seconds of a movement starting. The counter is
 *   not: with the screen off its batch waits in the sensor hub until the phone wakes, so its
 *   silence proves nothing by itself, and stillness also waits for
 *   [stillConfirmationMillis].
 * @property stillConfirmationMillis how long a completed flush of the counter vouches for its
 *   silence. A flush delivers every step counted up to when it was asked for, so a quiet window
 *   is still only once a flush asked for after it ended has completed, and stays still only while
 *   the latest such flush is younger than this. A phone that never completes one never says
 *   still.
 * @property stillRefreshMillis how long after a completed flush the counter is asked again while
 *   the phone is still, so a rest stays confirmed without a break while the phone is awake.
 * @property walkMovementGraceMillis how long after the last reading of a walk the
 *   significant-motion sensor may still fire for that walk: it fires a few seconds into a movement
 *   and the counter's batch may land up to 10 s late.
 * @property maximumSamples bound on the readings kept; only the last window's are ever needed.
 */
data class MotionEvidencePolicy(
    val onFootWindowMillis: Long = DEFAULT_ON_FOOT_WINDOW_MILLIS,
    val minimumOnFootSteps: Long = DEFAULT_MINIMUM_ON_FOOT_STEPS,
    val maximumStepsPerSecond: Double = DEFAULT_MAXIMUM_STEPS_PER_SECOND,
    val stillWindowMillis: Long = DEFAULT_STILL_WINDOW_MILLIS,
    val walkMovementGraceMillis: Long = DEFAULT_WALK_MOVEMENT_GRACE_MILLIS,
    val stillConfirmationMillis: Long = DEFAULT_STILL_CONFIRMATION_MILLIS,
    val stillRefreshMillis: Long = DEFAULT_STILL_REFRESH_MILLIS,
    val maximumSamples: Int = DEFAULT_MAXIMUM_SAMPLES
) {
    init {
        require(onFootWindowMillis > 0L && stillWindowMillis > 0L) { "Windows must be positive" }
        require(stillRefreshMillis in 1L until stillConfirmationMillis) {
            "The counter is asked again before its last confirmation runs out"
        }
        require(walkMovementGraceMillis >= 0L) { "The grace after a walk cannot be negative" }
        require(minimumOnFootSteps > 0L) { "A walk takes at least one step" }
        require(maximumStepsPerSecond > 0.0) { "The cadence ceiling must be positive" }
        require(maximumSamples >= 2) { "Two readings are the least a window can compare" }
    }

    companion object {
        const val DEFAULT_ON_FOOT_WINDOW_MILLIS = 30_000L
        const val DEFAULT_MINIMUM_ON_FOOT_STEPS = 15L
        const val DEFAULT_MAXIMUM_STEPS_PER_SECOND = 4.0
        const val DEFAULT_STILL_WINDOW_MILLIS = 30_000L
        const val DEFAULT_WALK_MOVEMENT_GRACE_MILLIS = 10_000L
        const val DEFAULT_STILL_CONFIRMATION_MILLIS = 20_000L
        const val DEFAULT_STILL_REFRESH_MILLIS = 10_000L
        const val DEFAULT_MAXIMUM_SAMPLES = 256

        val Standard = MotionEvidencePolicy()
    }
}

/**
 * What [MotionEvidence] says at one instant: [state]; [reconsiderAtEpochMillis], the instant
 * from which the same evidence, with nothing new heard, may say something else (`null` when only
 * a new reading can change it); and [flushFromEpochMillis], the instant from which the counter
 * should be asked to deliver its batch, because stillness waits on a flush (`null` when none
 * would change anything).
 */
data class MotionReading(
    val state: RecordingMotionState,
    val reconsiderAtEpochMillis: Long? = null,
    val flushFromEpochMillis: Long? = null
) {
    companion object {
        val Unknown = MotionReading(RecordingMotionState.UNKNOWN)
    }
}

/**
 * One listening run of the phone's own motion sensors, read as Auto-Pause motion evidence.
 *
 * The step counter is cumulative and reports on change, batched for up to ten seconds; the
 * significant-motion sensor fires when the phone starts moving in a way that may change where it
 * is (walking, cycling, riding in a car) and not for a phone in a pocket of someone sitting still.
 * Only readings that mean something firm become a state, as iOS keeps only activity it is
 * confident about:
 *
 * - **On foot** ([RecordingMotionState.PEDESTRIAN]): the counter rose by a walking cadence over
 *   the last [MotionEvidencePolicy.onFootWindowMillis]. It expires on its own once those steps
 *   are older than the window.
 * - **Moving** ([RecordingMotionState.MOVING]): the significant-motion sensor fired within the
 *   last [MotionEvidencePolicy.stillWindowMillis]. It ends stillness at once, whatever the kind of
 *   movement: a wheelchair, a pushchair, a phone on a handlebar or in a pack, and a scramble all
 *   count too few steps to be a walk.
 * - **Still** ([RecordingMotionState.STATIONARY]): the counter has reported, neither it nor the
 *   significant-motion sensor has stirred for [MotionEvidencePolicy.stillWindowMillis] since the
 *   last walk (or since listening began), and a flush of the counter asked for since then, within
 *   [MotionEvidencePolicy.stillConfirmationMillis], has confirmed no step was waiting in its batch.
 *   Without that confirmation stillness expires on its own. Movement without a walk withholds
 *   stillness until the next walk, because a ride or a roll whose vibration the sensor stops
 *   noticing would otherwise look like a rest. A phone without a significant-motion sensor never
 *   says still: a quiet counter alone is as true of a car as of a rest.
 * - **Carried** ([RecordingMotionState.NON_PEDESTRIAN]) is never said: neither sensor tells a ride
 *   from a roll or a scramble. Auto-Pause keeps telling a ride by the speed GPS measures, and no
 *   point of a recording is marked as carried from this evidence.
 *
 * Everything else, including a counter that has not reported yet, is
 * [RecordingMotionState.UNKNOWN], which leaves Auto-Pause on positions alone. Readings live in
 * memory for one run only: a new run, after a pause, a stop, or a crash, starts with nothing.
 * Times are on whatever clock the readings are stamped with; [readingAt] must use the same one.
 */
class MotionEvidence private constructor(
    val policy: MotionEvidencePolicy,
    val listeningSinceEpochMillis: Long,
    val detectsMovement: Boolean,
    private val samples: List<StepCountSample>,
    /** When the counter reached its latest count. */
    private val countChangedAtEpochMillis: Long?,
    /** The last reading that ended a walking cadence. */
    private val lastWalkEpochMillis: Long?,
    val lastMovementEpochMillis: Long?,
    /** Every reading taken up to here has been delivered, by the counter's word (a completed flush). */
    private val deliveredThroughEpochMillis: Long?
) {
    /** The run with [sample], the counter's cumulative count, added. */
    fun withSteps(sample: StepCountSample): MotionEvidence {
        // A count reported on activation carries the time of the last step ever counted, which
        // may be hours before listening began: it is the count the counter held then.
        val stamped = sample.copy(epochMillis = maxOf(sample.epochMillis, listeningSinceEpochMillis))
        val last = samples.lastOrNull()
        return when {
            sample.cumulativeSteps < 0L -> this
            last != null && stamped.epochMillis < last.epochMillis -> this
            // A count that drops was reset: nothing before it compares with what follows.
            last == null || stamped.cumulativeSteps < last.cumulativeSteps -> copy(
                samples = listOf(stamped),
                countChangedAtEpochMillis = stamped.epochMillis
            )
            else -> {
                val kept = pruned(samples + stamped, stamped.epochMillis)
                val walked = walkingSteps(kept, stamped.epochMillis)
                copy(
                    samples = kept,
                    countChangedAtEpochMillis = if (stamped.cumulativeSteps > last.cumulativeSteps) {
                        stamped.epochMillis
                    } else {
                        countChangedAtEpochMillis
                    },
                    lastWalkEpochMillis = if (isWalk(walked)) stamped.epochMillis else lastWalkEpochMillis
                )
            }
        }
    }

    /** The run with the significant-motion sensor having fired at [atEpochMillis]. */
    fun withMovement(atEpochMillis: Long): MotionEvidence {
        val stamped = maxOf(atEpochMillis, listeningSinceEpochMillis)
        return copy(lastMovementEpochMillis = maxOf(stamped, lastMovementEpochMillis ?: stamped))
    }

    /** The run with the counter's word that every reading up to [throughEpochMillis] is delivered. */
    fun withDelivered(throughEpochMillis: Long): MotionEvidence =
        copy(deliveredThroughEpochMillis = maxOf(throughEpochMillis, deliveredThroughEpochMillis ?: throughEpochMillis))

    /** What the run says at [nowEpochMillis]. */
    fun readingAt(nowEpochMillis: Long): MotionReading {
        val latest = samples.lastOrNull()
        val baseIndex = baseIndexAt(samples, nowEpochMillis)
        val footSteps = latest?.let { it.cumulativeSteps - samples[baseIndex].cumulativeSteps } ?: 0L
        val movedAt = lastMovementEpochMillis
        return when {
            latest != null && isWalk(footSteps) -> MotionReading(
                state = RecordingMotionState.PEDESTRIAN,
                reconsiderAtEpochMillis = onFootUntil(latest)
            )
            movedAt != null && nowEpochMillis < movedAt + policy.stillWindowMillis -> MotionReading(
                state = RecordingMotionState.MOVING,
                reconsiderAtEpochMillis = movedAt + policy.stillWindowMillis
            )
            latest == null -> MotionReading.Unknown
            footSteps > plausibleSteps -> MotionReading(
                state = RecordingMotionState.UNKNOWN,
                // The window says something else only once it opens after the next reading.
                reconsiderAtEpochMillis = samples.getOrNull(baseIndex + 1)?.let {
                    it.epochMillis + policy.onFootWindowMillis
                }
            )
            else -> stillnessAt(nowEpochMillis)
        }
    }

    private val plausibleSteps: Double
        get() = policy.maximumStepsPerSecond * policy.onFootWindowMillis / MILLIS_PER_SECOND

    private fun isWalk(steps: Long): Boolean = steps >= policy.minimumOnFootSteps && steps <= plausibleSteps

    /** Steps in the window ending at [atEpochMillis]. */
    private fun walkingSteps(readings: List<StepCountSample>, atEpochMillis: Long): Long =
        readings.last().cumulativeSteps - readings[baseIndexAt(readings, atEpochMillis)].cumulativeSteps

    /**
     * The count as the window ending at [atEpochMillis] opens: the last reading by then, or else
     * the first one at all.
     */
    private fun baseIndexAt(readings: List<StepCountSample>, atEpochMillis: Long): Int =
        readings.indexOfLast { it.epochMillis <= atEpochMillis - policy.onFootWindowMillis }.coerceAtLeast(0)

    /**
     * When a walk ends with nothing new heard: once the window's oldest reading is the first one
     * fewer than [MotionEvidencePolicy.minimumOnFootSteps] below the latest count.
     */
    private fun onFootUntil(latest: StepCountSample): Long {
        val flip = samples.first { latest.cumulativeSteps - it.cumulativeSteps < policy.minimumOnFootSteps }
        return flip.epochMillis + policy.onFootWindowMillis
    }

    private fun stillnessAt(nowEpochMillis: Long): MotionReading {
        val walkEnded = maxOf(listeningSinceEpochMillis, lastWalkEpochMillis ?: Long.MIN_VALUE)
        val movedAt = lastMovementEpochMillis
        // Moved since the last walk without walking: a ride, until the next walk says otherwise.
        val rodeSinceWalking = movedAt != null && movedAt > walkEnded + policy.walkMovementGraceMillis
        val quietSince = maxOf(
            listeningSinceEpochMillis,
            countChangedAtEpochMillis ?: Long.MIN_VALUE,
            movedAt ?: Long.MIN_VALUE
        )
        val stillFrom = quietSince + policy.stillWindowMillis
        // Only a flush asked for once the quiet window ended proves no step of it was batched.
        val confirmedAt = deliveredThroughEpochMillis?.takeIf { it >= stillFrom }
        return when {
            !detectsMovement || rodeSinceWalking -> MotionReading.Unknown
            nowEpochMillis < stillFrom -> MotionReading(
                state = RecordingMotionState.UNKNOWN,
                reconsiderAtEpochMillis = stillFrom,
                flushFromEpochMillis = stillFrom
            )
            confirmedAt != null && nowEpochMillis - confirmedAt <= policy.stillConfirmationMillis -> MotionReading(
                state = RecordingMotionState.STATIONARY,
                reconsiderAtEpochMillis = confirmedAt + policy.stillConfirmationMillis + 1,
                flushFromEpochMillis = confirmedAt + policy.stillRefreshMillis
            )
            // Quiet for long enough, but nothing confirms the counter has delivered what it
            // counted, or its last word has grown old: not still until a flush says so.
            else -> MotionReading(RecordingMotionState.UNKNOWN, flushFromEpochMillis = stillFrom)
        }
    }

    /**
     * Keeps the readings either window can still reach from [newestEpochMillis], plus the last
     * one before them, which is the count at the window's start.
     */
    private fun pruned(all: List<StepCountSample>, newestEpochMillis: Long): List<StepCountSample> {
        val horizon = newestEpochMillis - maxOf(policy.onFootWindowMillis, policy.stillWindowMillis)
        val baseIndex = all.indexOfLast { it.epochMillis <= horizon }.coerceAtLeast(0)
        val reachable = all.subList(baseIndex, all.size)
        return reachable.subList(maxOf(0, reachable.size - policy.maximumSamples), reachable.size).toList()
    }

    private fun copy(
        samples: List<StepCountSample> = this.samples,
        countChangedAtEpochMillis: Long? = this.countChangedAtEpochMillis,
        lastWalkEpochMillis: Long? = this.lastWalkEpochMillis,
        lastMovementEpochMillis: Long? = this.lastMovementEpochMillis,
        deliveredThroughEpochMillis: Long? = this.deliveredThroughEpochMillis
    ): MotionEvidence = MotionEvidence(
        policy = policy,
        listeningSinceEpochMillis = listeningSinceEpochMillis,
        detectsMovement = detectsMovement,
        samples = samples,
        countChangedAtEpochMillis = countChangedAtEpochMillis,
        lastWalkEpochMillis = lastWalkEpochMillis,
        lastMovementEpochMillis = lastMovementEpochMillis,
        deliveredThroughEpochMillis = deliveredThroughEpochMillis
    )

    companion object {
        private const val MILLIS_PER_SECOND = 1000.0

        /**
         * A run that began listening at [sinceEpochMillis] with a step counter, and with a
         * significant-motion sensor too when [detectsMovement].
         */
        fun listening(
            sinceEpochMillis: Long,
            detectsMovement: Boolean,
            policy: MotionEvidencePolicy = MotionEvidencePolicy.Standard
        ): MotionEvidence = MotionEvidence(
            policy = policy,
            listeningSinceEpochMillis = sinceEpochMillis,
            detectsMovement = detectsMovement,
            samples = emptyList(),
            countChangedAtEpochMillis = null,
            lastWalkEpochMillis = null,
            lastMovementEpochMillis = null,
            deliveredThroughEpochMillis = null
        )
    }
}
