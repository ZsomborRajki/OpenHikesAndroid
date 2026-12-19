package app.openhikes.core.model

/**
 * A recording walked due north: dense fixes with the steps counted between them, then one sparse
 * leg, for checking what a count across that leg is taken to say.
 */
internal object StepWalkFixtures {
    const val T0 = 1_780_000_000_000L
    const val LATITUDE = 47.715
    const val LONGITUDE = 12.8317
    const val METERS_PER_DEGREE = 111_195.0
    const val DENSE_LEGS = 25
    const val LEG_SECONDS = 10L
    const val LEG_METERS = 13.34
    const val STEPS_PER_LEG = 18L
    const val FIRST_COUNT = 5_000L
    const val ELEVATION_METERS = 600.0

    /** [points] and the counter's [trace] across them; the sparse leg ends at the last point. */
    class Walk(val points: List<RecordingPoint>, val trace: StepCountTrace) {
        val sparseLeg: Int get() = points.lastIndex
        val sparseFrom: RecordingPoint get() = points[points.lastIndex - 1]
        val sparseTo: RecordingPoint get() = points.last()
    }

    fun point(northMeters: Double, millis: Long, flags: Int = 0, elevationMeters: Double? = ELEVATION_METERS) =
        RecordingPoint(
            latitude = LATITUDE + northMeters / METERS_PER_DEGREE,
            longitude = LONGITUDE,
            timestampEpochMillis = millis,
            horizontalAccuracyMeters = 5.0,
            elevationMeters = elevationMeters,
            flags = flags
        )

    /**
     * [denseLegs] dense legs of [legSeconds], the leg at index i [legMeters] long with
     * [stepsPerLeg] steps, read at each fix from [firstReadingMillis] on, then a sparse leg of
     * [sparseSeconds] and [sparseMeters] with [sparseSteps] spread over readings every
     * [readingMillis]. Each dense leg climbs [legRise], the sparse leg [sparseRise]; halfway
     * across the sparse leg the hiker stands still for [restSeconds] more, with no readings.
     */
    @Suppress("LongParameterList")
    fun walk(
        sparseSteps: Long,
        sparseSeconds: Long = 130L,
        sparseMeters: Double = 178.0,
        lastFlags: Int = 0,
        denseLegs: Int = DENSE_LEGS,
        legSeconds: Long = LEG_SECONDS,
        legMeters: (Int) -> Double = { LEG_METERS },
        stepsPerLeg: (Int) -> Long = { STEPS_PER_LEG },
        readingMillis: Long = 10_000L,
        firstReadingMillis: Long = T0,
        legRise: Double = 0.0,
        sparseRise: Double = 0.0,
        restSeconds: Long = 0L
    ): Walk {
        val points = ArrayList<RecordingPoint>()
        val readings = ArrayList<Pair<Long, Long>>()
        var north = 0.0
        var up = ELEVATION_METERS
        var count = FIRST_COUNT
        for (index in 0..denseLegs) {
            val millis = T0 + index * legSeconds * 1_000
            if (index > 0) {
                val steps = stepsPerLeg(index - 1)
                val previous = millis - legSeconds * 1_000
                if (firstReadingMillis in (previous + 1) until millis) {
                    readings +=
                        firstReadingMillis to count + steps * (firstReadingMillis - previous) / (millis - previous)
                }
                north += legMeters(index - 1)
                up += legRise
                count += steps
            }
            points += point(north, millis, elevationMeters = up)
            if (millis >= firstReadingMillis) readings += millis to count
        }
        val sparseStart = points.last().timestampEpochMillis
        val walkingMillis = sparseSeconds * 1_000
        val restStart = sparseStart + walkingMillis / 2
        val restMillis = restSeconds * 1_000
        val sparseEnd = sparseStart + walkingMillis + restMillis
        var walked = readingMillis
        while (walked < walkingMillis) {
            val t = if (sparseStart + walked < restStart) sparseStart + walked else sparseStart + walked + restMillis
            readings += t to count + sparseSteps * walked / walkingMillis
            walked += readingMillis
        }
        readings += sparseEnd to count + sparseSteps
        points += point(north + sparseMeters, sparseEnd, flags = lastFlags, elevationMeters = up + sparseRise)
        return Walk(points, trace(readings, listeningFrom = T0))
    }

    /** One run of the counter, listening from [listeningFrom], through [readings] of a time and the count then. */
    fun trace(readings: List<Pair<Long, Long>>, listeningFrom: Long = readings.first().first): StepCountTrace {
        val log = StepCountLog()
        val run = log.begin(listeningFrom)
        readings.forEach { (millis, count) -> log.add(run, StepCountSample(millis, count)) }
        return log.snapshot(readings.last().first)
    }
}
