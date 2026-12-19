package app.openhikes.core.model

/**
 * One cumulative step-counter reading, already mapped onto the wall clock the recording's fixes use.
 */
data class StepCountSample(val epochMillis: Long, val cumulativeSteps: Long)

/**
 * What the step counter can say about the steps taken between two instants: at least [minimum]
 * and at most [maximum]. The two differ where readings arrived in chunks around an end of the
 * interval, so a wide span means the count itself is unsure.
 */
data class StepCountSpan(val minimum: Long, val maximum: Long) {
    val midpoint: Double
        get() = (minimum + maximum) / 2.0

    val width: Long
        get() = maximum - minimum
}

/**
 * Immutable view of a [StepCountLog]: one list of readings per uninterrupted run of the counter.
 *
 * A run starts at its first reading, not when listening began: until the counter has reported
 * once, its value is unknown (a sensor that starts late). It ends at its last reading, or later
 * only as far as the hardware confirmed it had delivered every batched reading (a completed
 * flush), and never past when listening stopped. Silence after the last reading means standing
 * still only up to that confirmation: before it, readings may still sit in the hardware's batch.
 * A count is only defined inside one run, so an interval that touches a pause, a counter reset,
 * a reboot or a crash has no step count.
 */
class StepCountTrace internal constructor(private val runs: List<Run>) {
    internal data class Run(val samples: List<StepCountSample>, val endEpochMillis: Long)

    val isEmpty: Boolean
        get() = runs.all { it.samples.isEmpty() }

    /** Steps taken between [fromEpochMillis] and [toEpochMillis], or `null` when no single run covers both. */
    fun stepsBetween(fromEpochMillis: Long, toEpochMillis: Long): StepCountSpan? {
        val run = runs.firstOrNull { it.covers(fromEpochMillis) && it.covers(toEpochMillis) }
            ?.takeIf { toEpochMillis >= fromEpochMillis }
            ?: return null
        val start = run.countAt(fromEpochMillis)
        val end = run.countAt(toEpochMillis)
        return StepCountSpan(
            minimum = maxOf(0L, end.first - start.second),
            maximum = maxOf(0L, end.second - start.first)
        )
    }

    /**
     * How long of the time between [fromEpochMillis] and [toEpochMillis] was spent walking, or
     * `null` when no single run covers both: a stretch between readings stepped slower than
     * [REST_CADENCE] is a rest, and its time is left out. The counter reports on every step, so
     * the reading that ends a rest comes with the first steps after it.
     */
    fun walkingMillisBetween(fromEpochMillis: Long, toEpochMillis: Long): Long? {
        val run = runs.firstOrNull { it.covers(fromEpochMillis) && it.covers(toEpochMillis) }
            ?.takeIf { toEpochMillis >= fromEpochMillis }
            ?: return null
        val inside = run.samples.filter { it.epochMillis in (fromEpochMillis + 1) until toEpochMillis }
        val start = StepCountSample(fromEpochMillis, run.countAt(fromEpochMillis).midpoint())
        val end = StepCountSample(toEpochMillis, run.countAt(toEpochMillis).midpoint())
        return (listOf(start) + inside + end).zipWithNext { earlier, later ->
            val millis = later.epochMillis - earlier.epochMillis
            val steps = (later.cumulativeSteps - earlier.cumulativeSteps).coerceAtLeast(0L)
            if (steps * MILLIS_PER_SECOND < millis * REST_CADENCE) 0L else millis
        }.sum()
    }

    private fun Pair<Long, Long>.midpoint(): Long = (first + second) / 2

    private fun Run.covers(epochMillis: Long): Boolean =
        samples.isNotEmpty() && epochMillis >= samples.first().epochMillis && epochMillis <= endEpochMillis

    /** Lowest and highest cumulative count the counter can have had at [epochMillis]. */
    private fun Run.countAt(epochMillis: Long): Pair<Long, Long> {
        var low = 0
        var high = samples.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (samples[mid].epochMillis <= epochMillis) low = mid else high = mid - 1
        }
        val before = samples[low]
        val after = samples.getOrNull(low + 1)
        return when {
            before.epochMillis == epochMillis || after == null -> before.cumulativeSteps to before.cumulativeSteps
            else -> before.cumulativeSteps to after.cumulativeSteps
        }
    }

    companion object {
        /** Slower than a step every two seconds is standing, not walking. */
        const val REST_CADENCE = 0.5
        private const val MILLIS_PER_SECOND = 1_000.0
    }
}

/**
 * Bounded in-memory log of one recording's step-counter readings, split into runs.
 *
 * The hardware counter is cumulative and on-change, so a reading only says the count *reached*
 * a value at its time. Readings closer together than [THINNING_MILLIS] replace each other, which
 * only widens the span a count can fall in and keeps a long day at a few thousand entries.
 * Readings that go back in time are ignored; a count that drops (a counter reset or a reboot)
 * ends the run. Readings batched by the hardware may arrive after listening stopped: they still
 * join their own closed run when they predate its end. Nothing here is ever written to disk.
 */
class StepCountLog(private val maximumSamples: Int = DEFAULT_MAXIMUM_SAMPLES) {
    private class MutableRun(val listenerId: Long, val startRequestedAtEpochMillis: Long) {
        val samples = ArrayList<StepCountSample>()
        var endEpochMillis: Long? = null
        var deliveredThroughEpochMillis: Long? = null
    }

    private val runs = ArrayList<MutableRun>()
    private var sampleCount = 0
    private var nextListenerId = 1L

    /**
     * Opens a new run at [atEpochMillis], closing a still-open one there first, and returns the
     * id its readings must be [add]ed under. Ids never repeat, even across [clear], so a late
     * reading from an earlier listener can never land in a later run or recording.
     */
    fun begin(atEpochMillis: Long): Long {
        end(atEpochMillis)
        val id = nextListenerId++
        runs.add(MutableRun(listenerId = id, startRequestedAtEpochMillis = atEpochMillis))
        return id
    }

    /** Closes the open run at [atEpochMillis]; later readings no longer extend it. */
    fun end(atEpochMillis: Long) {
        val open = runs.lastOrNull()?.takeIf { it.endEpochMillis == null } ?: return
        open.endEpochMillis = maxOf(atEpochMillis, open.samples.lastOrNull()?.epochMillis ?: atEpochMillis)
    }

    /**
     * Records that every reading [listenerId] took up to [throughEpochMillis] has been delivered
     * (the hardware completed a flush requested then), so silence before it means no steps.
     */
    fun confirmDelivered(listenerId: Long, throughEpochMillis: Long) {
        val run = runs.lastOrNull { it.listenerId == listenerId } ?: return
        val earlier = run.deliveredThroughEpochMillis ?: throughEpochMillis
        run.deliveredThroughEpochMillis = maxOf(earlier, throughEpochMillis)
    }

    fun add(listenerId: Long, sample: StepCountSample) {
        val run = runs.lastOrNull { it.listenerId == listenerId } ?: return
        val endsAt = run.endEpochMillis
        when {
            sampleCount >= maximumSamples -> closeWhenFull(run)
            sample.cumulativeSteps < 0L || (endsAt != null && sample.epochMillis > endsAt) -> Unit
            else -> record(run, sample)
        }
    }

    private fun closeWhenFull(run: MutableRun) {
        // Full: the count stops being known here, so the run must not claim later silence.
        val last = run.samples.lastOrNull() ?: return
        if (run.endEpochMillis == null) run.endEpochMillis = last.epochMillis
    }

    private fun record(run: MutableRun, sample: StepCountSample) {
        // A reading stamped before listening began is the count the counter still held then.
        val stamped = if (sample.epochMillis < run.startRequestedAtEpochMillis) {
            sample.copy(epochMillis = run.startRequestedAtEpochMillis)
        } else {
            sample
        }
        val last = run.samples.lastOrNull()
        when {
            last == null -> append(run, stamped)
            stamped.epochMillis < last.epochMillis -> Unit
            stamped.cumulativeSteps < last.cumulativeSteps -> splitAfterReset(run, last, stamped)
            else -> appendThinned(run, stamped)
        }
    }

    fun clear() {
        runs.clear()
        sampleCount = 0
    }

    fun snapshot(nowEpochMillis: Long): StepCountTrace = StepCountTrace(
        runs.filter { it.samples.isNotEmpty() }.map { run ->
            val lastReading = run.samples.last().epochMillis
            val confirmed = minOf(run.endEpochMillis ?: nowEpochMillis, run.deliveredThroughEpochMillis ?: lastReading)
            StepCountTrace.Run(samples = run.samples.toList(), endEpochMillis = maxOf(lastReading, confirmed))
        }
    )

    private fun splitAfterReset(run: MutableRun, last: StepCountSample, sample: StepCountSample) {
        val previousEnd = run.endEpochMillis
        run.endEpochMillis = last.epochMillis
        val next = MutableRun(listenerId = run.listenerId, startRequestedAtEpochMillis = sample.epochMillis)
        next.endEpochMillis = previousEnd
        runs.add(next)
        append(next, sample)
    }

    private fun appendThinned(run: MutableRun, sample: StepCountSample) {
        val samples = run.samples
        if (samples.size >= 2 && sample.epochMillis - samples[samples.size - 2].epochMillis < THINNING_MILLIS) {
            samples[samples.size - 1] = sample
        } else {
            append(run, sample)
        }
    }

    private fun append(run: MutableRun, sample: StepCountSample) {
        run.samples.add(sample)
        sampleCount += 1
    }

    companion object {
        const val THINNING_MILLIS = 5_000L

        /** About 35 hours of steady walking at the thinned rate of two readings per five seconds. */
        const val DEFAULT_MAXIMUM_SAMPLES = 50_000
    }
}
