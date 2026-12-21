package app.openhikes.core.model

/**
 * Whether a time read from someone else's file can be a moment a person walked. The same bounds as
 * the iOS app's rule of this name.
 *
 * A route's duration is its last time minus its first, and its date is its first, so one placeholder
 * at the front of a file makes a two-hour walk decades long and files it under the wrong year: the
 * Unix epoch an unset `Location.time` becomes, year 1 from .NET's `DateTime.MinValue`, the 1989-12-31
 * epoch of FIT files. A time that fails is read as missing, as an impossible height is
 * ([PlausibleElevation]): the position is kept, since the line can do without the time.
 */
object PlausibleTimestamp {
    /** The first instant accepted, 1990-01-01T00:00:00Z: before any GPS track, after every placeholder above. */
    const val EARLIEST_EPOCH_MILLIS = 631_152_000_000L

    /** How far past now a time may be: a day, for a device whose clock is a time zone ahead of this one's. */
    const val FUTURE_TOLERANCE_MILLIS = 24L * 60L * 60L * 1_000L

    /** [epochMillis] if a person can have walked then as of [nowEpochMillis], or `null`. */
    fun validated(epochMillis: Long?, nowEpochMillis: Long): Long? =
        epochMillis?.takeIf { it >= EARLIEST_EPOCH_MILLIS && it - FUTURE_TOLERANCE_MILLIS <= nowEpochMillis }
}
