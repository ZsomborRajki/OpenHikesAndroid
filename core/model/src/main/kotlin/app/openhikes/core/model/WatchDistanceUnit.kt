package app.openhikes.core.model

/**
 * Which unit the phone shows figures in, as far as the watch has heard. The watch draws everything in
 * this one unit, whatever unit came with a reading or a trail.
 */
object WatchDistanceUnit {
    /**
     * [settings], the last unit the phone's settings message gave ([WatchPhoneSettings.distanceUnit]),
     * is the one that counts: the phone sends it whenever it changes and at every ask of the watch's.
     *
     * With none, the phone app is from before it said so there. It still names its unit with each
     * [reading] of a hike under way and each of the [trails] it sends, so the newest of those by the
     * phone's clock stands in. An idle reading says metric whatever the phone shows, so it counts for
     * nothing. `null` when the phone has not said at all.
     */
    fun ofPhone(settings: DistanceUnit?, reading: WatchPhoneRecording?, trails: List<WatchTrail>): DistanceUnit? {
        if (settings != null) return settings
        val underWay = reading?.takeIf { it.isActive }?.let { it.updatedAtEpochMillis to it.distanceUnit }
        val sent = trails.map { it.sentAtEpochMillis to it.distanceUnit }
        return (sent + listOfNotNull(underWay)).maxByOrNull { (saidAt, _) -> saidAt }?.second
    }
}
