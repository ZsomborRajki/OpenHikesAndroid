package app.openhikes.core.model

/**
 * Which unit the phone shows figures in, as far as the watch has heard. The watch draws everything in
 * this one unit, whatever unit came with a reading or a trail.
 */
object WatchDistanceUnit {
    /** A [unit] the phone named with a reading, at [atEpochMillis] by its own clock. */
    data class Said(val unit: DistanceUnit, val atEpochMillis: Long)

    /**
     * The unit [reading] names; `null` when it says nothing of it. An idle one never does: it says
     * metric whatever the phone shows.
     */
    fun saidBy(reading: WatchPhoneRecording?): Said? =
        reading?.takeIf { it.isActive }?.let { Said(it.distanceUnit, it.updatedAtEpochMillis) }

    /**
     * [settings], the last unit the phone's settings message gave ([WatchPhoneSettings.distanceUnit]),
     * is the one that counts: the phone sends it whenever it changes and at every ask of the watch's.
     *
     * With none, the phone app is from before it said so there. It still names its unit with each
     * reading of a hike under way, the last of which is [reading] ([saidBy]) though that hike has
     * ended since, and with each of the [trails] it sends. The newest of those by the phone's clock
     * stands in. `null` when the phone has not said at all.
     */
    fun ofPhone(settings: DistanceUnit?, reading: Said?, trails: List<WatchTrail>): DistanceUnit? {
        if (settings != null) return settings
        val sent = trails.map { Said(it.distanceUnit, it.sentAtEpochMillis) }
        return (sent + listOfNotNull(reading)).maxByOrNull { it.atEpochMillis }?.unit
    }
}
