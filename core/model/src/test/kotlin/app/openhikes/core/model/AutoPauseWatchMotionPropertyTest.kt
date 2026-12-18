package app.openhikes.core.model

import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Test

/**
 * The rule motion evidence is held to, checked over many generated hikes rather than a few hand-picked
 * ones: each sequence of fixes, GPS outages and timer ticks runs through two [AutoPauseWatch]es, one
 * hearing the answers Android's motion evidence can give and one on positions alone, and the two may
 * part ways only as the rule allows.
 *
 * - The sensors never move a resume and never call a stop GPS would not, except a silent stop that
 *   motion says is still: still at that moment, with nothing but still heard since the last good fix
 *   apart from unknown, and an unbroken still run that began within
 *   [AutoPausePolicy.motionLagSeconds] of that fix.
 * - A hiker the sensors never call still is never paused by them at all: the only way the runs part is
 *   a silent stop the sensors withhold.
 *
 * Android's evidence never says carried ([MotionEvidence] leaves rides to GPS speed), so the answers
 * drawn are unknown, still, on foot and moving.
 */
class AutoPauseWatchMotionPropertyTest {
    private val policy = AutoPausePolicy.Standard

    @Test
    fun answersThatNeverSayStillOnlyEverWithholdAStop() {
        val answers = listOf(AutoPauseWatch.Motion.UNKNOWN, AutoPauseWatch.Motion.ON_FOOT, AutoPauseWatch.Motion.MOVING)
        repeat(SEQUENCES) { seed ->
            val steps = generate(Random(seed), answers)
            val divergence = firstDivergence(steps) ?: return@repeat
            assertWithMessage("seed $seed, step ${divergence.index}: ${divergence.step}")
                .that(
                    divergence.step is Step.Tick &&
                        divergence.gpsAlone is AutoPauseWatch.Event.Stopped &&
                        divergence.withSensors == null
                )
                .isTrue()
        }
    }

    @Test
    fun anyAnswersPartFromGpsAloneOnlyAsTheRuleAllows() {
        val answers = listOf(
            AutoPauseWatch.Motion.UNKNOWN,
            AutoPauseWatch.Motion.STATIONARY,
            AutoPauseWatch.Motion.ON_FOOT,
            AutoPauseWatch.Motion.MOVING
        )
        var sensorOnlyStops = 0
        repeat(SEQUENCES) { seed ->
            val steps = generate(Random(seed), answers)
            val divergence = firstDivergence(steps) ?: return@repeat
            val message = "seed $seed, step ${divergence.index}: ${divergence.step}"
            val step = divergence.step
            assertWithMessage(message).that(step).isInstanceOf(Step.Tick::class.java)
            if (divergence.withSensors == null) {
                // The sensors withheld a stop GPS alone called.
                assertWithMessage(
                    message
                ).that(divergence.gpsAlone).isInstanceOf(AutoPauseWatch.Event.Stopped::class.java)
            } else {
                sensorOnlyStops++
                assertWithMessage(message).that(divergence.gpsAlone).isNull()
                assertWithMessage(
                    message
                ).that(divergence.withSensors).isInstanceOf(AutoPauseWatch.Event.Stopped::class.java)
                assertWithMessage(message).that(stillThroughoutSinceLastGoodFix(steps, divergence.index)).isTrue()
            }
        }
        // The generator reaches the case the rule is about, so the check above is not vacuous.
        assertWithMessage("sensor-only stops generated").that(sensorOnlyStops).isGreaterThan(0)
    }

    private sealed interface Step {
        val atMillis: Long
        val motion: AutoPauseWatch.Motion

        data class Fix(val fix: AutoPauseWatch.Fix) : Step {
            override val atMillis: Long get() = fix.timestampEpochMillis
            override val motion: AutoPauseWatch.Motion get() = fix.motion
        }

        data class Tick(override val atMillis: Long, override val motion: AutoPauseWatch.Motion) : Step
    }

    private data class Divergence(
        val index: Int,
        val step: Step,
        val withSensors: AutoPauseWatch.Event?,
        val gpsAlone: AutoPauseWatch.Event?
    )

    /** Runs [steps] through both watches and returns the first step whose events differ. */
    private fun firstDivergence(steps: List<Step>): Divergence? {
        val withSensors = AutoPauseWatch(policy)
        val gpsAlone = AutoPauseWatch(policy)
        steps.forEachIndexed { index, step ->
            val (sensed, alone) = when (step) {
                is Step.Fix -> withSensors.observe(step.fix) to
                    gpsAlone.observe(step.fix.copy(motion = AutoPauseWatch.Motion.UNKNOWN))
                is Step.Tick -> withSensors.tick(step.atMillis, step.motion) to
                    gpsAlone.tick(step.atMillis, AutoPauseWatch.Motion.UNKNOWN)
            }
            if (sensed != alone) return Divergence(index, step, sensed, alone)
        }
        return null
    }

    /**
     * Motion says still at [index], says nothing but still or unknown after the last good fix, and its
     * latest unbroken still run began within the motion lag of that fix.
     */
    private fun stillThroughoutSinceLastGoodFix(steps: List<Step>, index: Int): Boolean {
        val lastGoodFix = (index downTo 0).firstOrNull { i ->
            val step = steps[i]
            step is Step.Fix && step.fix.horizontalAccuracyMeters <= policy.maximumFixAccuracyMeters
        } ?: return false
        val placedAt = steps[lastGoodFix].atMillis
        val heard = steps.subList(lastGoodFix, index + 1)
        val movedSinceFix = heard.any { it.atMillis > placedAt && it.motion.ends() }
        val stillRunStart = (index downTo 0).takeWhile { steps[it].motion == AutoPauseWatch.Motion.STATIONARY }
            .lastOrNull()
            ?.let { steps[it].atMillis }
        return steps[index].motion == AutoPauseWatch.Motion.STATIONARY &&
            !movedSinceFix &&
            stillRunStart != null &&
            stillRunStart - placedAt <= (policy.motionLagSeconds * MILLIS_PER_SECOND).toLong()
    }

    private fun AutoPauseWatch.Motion.ends(): Boolean = this == AutoPauseWatch.Motion.ON_FOOT ||
        this == AutoPauseWatch.Motion.MOVING ||
        this == AutoPauseWatch.Motion.CARRIED

    private enum class Activity(val speedMps: Double) {
        RESTING(0.0),
        STROLLING(0.3),
        WALKING(1.3),
        RIDING(14.0)
    }

    /**
     * A hike of rests, strolls, walks and rides, with GPS that sometimes fixes poorly and sometimes goes
     * quiet for minutes while the Auto-Pause timer and motion changes still ask. Motion answers hold for
     * a while and change at random, as evidence does, unrelated to what the hiker really does: the rule
     * must hold whatever the sensors say.
     */
    private fun generate(random: Random, answers: List<AutoPauseWatch.Motion>): List<Step> {
        val steps = ArrayList<Step>()
        var now = BASE_MILLIS
        var north = 0.0
        var east = 0.0
        var heading = 0.0
        var activity = Activity.RESTING
        var answer = answers.random(random)
        var outageUntil = Long.MIN_VALUE
        repeat(STEPS_PER_SEQUENCE) {
            val stepSeconds = random.nextInt(1, 16)
            if (random.nextDouble() < ACTIVITY_CHANGE) {
                activity = Activity.entries.random(random)
                heading = random.nextDouble(0.0, 2 * PI)
            }
            if (random.nextDouble() < ANSWER_CHANGE) answer = answers.random(random)
            val travelled = activity.speedMps * stepSeconds
            north += travelled * cos(heading)
            east += travelled * sin(heading)
            now += stepSeconds * MILLIS_PER_SECOND.toLong()
            if (now >= outageUntil && random.nextDouble() < OUTAGE_CHANCE) {
                outageUntil = now + random.nextLong(60_000L, 900_000L)
            }
            val inOutage = now < outageUntil
            steps += if (inOutage || random.nextDouble() < TICK_CHANCE) {
                Step.Tick(now, answer)
            } else {
                val jitter = random.nextDouble(0.0, 6.0)
                val accuracy = if (random.nextDouble() < POOR_FIX_CHANCE) {
                    random.nextDouble(55.0, 150.0)
                } else {
                    random.nextDouble(3.0, 25.0)
                }
                Step.Fix(
                    AutoPauseWatch.Fix(
                        latitude = BASE_LATITUDE + (north + jitter) / METERS_PER_DEGREE,
                        longitude =
                        BASE_LONGITUDE + (east + jitter) / (METERS_PER_DEGREE * cos(BASE_LATITUDE * PI / 180)),
                        timestampEpochMillis = now,
                        horizontalAccuracyMeters = accuracy,
                        elevationMeters = 500.0 + random.nextDouble(-4.0, 4.0),
                        speedMps = activity.speedMps + random.nextDouble(0.0, 0.5),
                        motion = answer
                    )
                )
            }
        }
        return steps
    }

    private companion object {
        const val SEQUENCES = 600
        const val STEPS_PER_SEQUENCE = 400
        const val ACTIVITY_CHANGE = 0.03
        const val ANSWER_CHANGE = 0.08
        const val OUTAGE_CHANCE = 0.02
        const val TICK_CHANCE = 0.2
        const val POOR_FIX_CHANCE = 0.1
        const val BASE_MILLIS = 1_767_225_600_000L
        const val BASE_LATITUDE = 47.7185
        const val BASE_LONGITUDE = 12.8317
        const val METERS_PER_DEGREE = 111_320.0
        const val MILLIS_PER_SECOND = 1000.0
    }
}
