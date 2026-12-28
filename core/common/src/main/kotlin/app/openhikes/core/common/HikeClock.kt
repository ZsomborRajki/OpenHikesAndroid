package app.openhikes.core.common

import app.openhikes.core.model.HikeClockMark
import app.openhikes.core.model.LocationFix
import java.time.Instant
import java.util.EnumSet

/** What keeps the [HikeClock] on the time it began with. */
enum class HikeClockUse {
    /**
     * A walk that may be about to start by itself: its evidence has to stay in order, but no hike
     * has begun, so a recording that starts takes the device's time afresh.
     */
    SETTING_OFF,

    /** A walk along a trail under way. */
    FOLLOWING,

    /** A recording under way, paused or not. */
    RECORDING
}

/**
 * The one clock every time of a hike is on, on the phone and on the watch: the device's wall clock
 * as it read when the hike began, carried on by the time elapsed since.
 *
 * ## Why not the wall clock, or the fix's own time
 *
 * A location fix says when it was taken twice: `Location.time`, from the satellites, and the
 * elapsed realtime at which the device got it. The device's wall clock is a third clock, which the
 * hiker, the network or a paired phone can move at any moment. Comparing one with another refuses
 * good fixes: a phone six seconds behind GPS time would keep no point of a hike. So a fix is
 * stamped by its elapsed realtime alone ([epochMillisAt]), and so is everything it is compared
 * with: its age, the point before it, pauses, Auto-Pause's wait, a walk's active time, step counts.
 *
 * A fix is put on this clock ([placed]) by the engine that uses it, at the moment it does. Until a
 * hike holds the clock it still moves with the wall clock, so a time worked out when a fix was
 * delivered can be hours off by the time the fix leaves a queue.
 *
 * ## While a hike is under way
 *
 * [hold] keeps the clock on the time it has: from then on it only runs, one second a second, and a
 * change of the wall clock moves nothing. A hike's times are therefore in order and its durations
 * true, and they start from what the device's clock said when it began. A hike begun on a wrong
 * clock stays on it to the end, one hike on one clock, rather than jump when the clock is put
 * right. With nothing under way this is the device's wall clock.
 *
 * On the phone the recorder may take hold before the walk releases the clock. That brief overlap
 * keeps time continuous through the handoff even if the wall clock has changed. `OutingOwner` in
 * `:core:location` decides which outing continues. Once the recording runs, the walk ends.
 *
 * ## Across processes and reboots
 *
 * A hike's journal keeps a [mark], and [hold] carries the clock on from it. Within one boot that is
 * exact. Across a reboot the wall clock is the only one that ran, so the time that passed is taken
 * from it, and is never less than none: a wall clock found behind where it was cannot put a time
 * before one already stored.
 *
 * Wherever a time leaves the hike for something that runs on the wall clock (a notification's
 * stopwatch, the time a photo was taken, dusk), [toWallClock] and [fromWallClock] convert it.
 */
@Suppress("TooManyFunctions") // The four of a clock, and one per way a time or a fix meets it.
class HikeClock(private val device: OpenHikesClock) : OpenHikesClock {
    private val uses = EnumSet.noneOf(HikeClockUse::class.java)

    /** This clock's time at elapsed realtime zero while held; `null` while it is the wall clock. */
    @Volatile
    private var heldEpochAtBootMillis: Long? = null

    override fun now(): Instant =
        heldEpochAtBootMillis?.let { Instant.ofEpochMilli(it + device.monotonicMillis()) } ?: device.now()

    override fun monotonicMillis(): Long = device.monotonicMillis()

    override fun bootCount(): Int = device.bootCount()

    override fun mark(): HikeClockMark = device.mark().let { mark ->
        mark.copy(epochMillis = epochMillisAt(mark.elapsedRealtimeMillis))
    }

    /** This clock's time when the device's elapsed realtime was [elapsedRealtimeMillis]. */
    fun epochMillisAt(elapsedRealtimeMillis: Long): Long = epochAtBootMillis() + elapsedRealtimeMillis

    /** [fix] with its time as this clock tells it now; one no device stamped keeps the time it has. */
    fun placed(fix: LocationFix): LocationFix =
        fix.elapsedRealtimeMillis?.let { fix.copy(timestampEpochMillis = epochMillisAt(it)) } ?: fix

    /** The elapsed realtime at which this clock reads [epochMillis]. */
    fun elapsedRealtimeAt(epochMillis: Long): Long = epochMillis - epochAtBootMillis()

    /** What the device's wall clock says now. */
    fun wallEpochMillis(): Long = device.nowEpochMillis()

    /** [epochMillis] of this clock, as the device's wall clock would show that moment now. */
    fun toWallClock(epochMillis: Long): Long = epochMillis + wallAheadMillis()

    /** The moment the device's wall clock calls [wallEpochMillis], on this clock. */
    fun fromWallClock(wallEpochMillis: Long): Long = wallEpochMillis - wallAheadMillis()

    /**
     * Keeps this clock running as it is for as long as [use] needs it, from the device's wall clock
     * or [from] the mark of a hike being carried on. A recording keeps the time of a walk already
     * under way. [HikeClockUse.SETTING_OFF] alone does not set the recording's clock.
     *
     * The clock never starts behind [notBeforeEpochMillis], the last time the hike has stored.
     */
    @Synchronized
    fun hold(use: HikeClockUse, from: HikeClockMark? = null, notBeforeEpochMillis: Long = 0L) {
        val elapsed = device.monotonicMillis()
        val standing = heldEpochAtBootMillis.takeIf { (use in uses && from == null) || isHeldAgainst(use) }
        val epochAtBoot = standing ?: ((from?.let(::carriedOn) ?: device.nowEpochMillis()) - elapsed)
        uses += use
        heldEpochAtBootMillis = maxOf(epochAtBoot, notBeforeEpochMillis - elapsed)
    }

    /**
     * What this clock reads now, or would once [hold] carried it on from [mark]: how long ago a hike an
     * ended process left stored something, asked without holding the clock for it.
     */
    fun epochMillisCarriedOnFrom(mark: HikeClockMark?): Long =
        if (heldEpochAtBootMillis == null && mark != null) carriedOn(mark) else nowEpochMillis()

    /** Lets go of [hold]; the clock follows the device's wall clock again once nothing holds it. */
    @Synchronized
    fun release(use: HikeClockUse) {
        uses -= use
        if (uses.isEmpty()) heldEpochAtBootMillis = null
    }

    private fun isHeldAgainst(use: HikeClockUse): Boolean = uses.any { other ->
        other != use && !(use == HikeClockUse.RECORDING && other == HikeClockUse.SETTING_OFF)
    }

    /** What this clock reads now when it read [mark] then. */
    private fun carriedOn(mark: HikeClockMark): Long {
        val elapsed = device.monotonicMillis() - mark.elapsedRealtimeMillis
        val sameBoot = mark.bootCount == device.bootCount() && elapsed >= 0L
        val passed = if (sameBoot) elapsed else (device.nowEpochMillis() - mark.wallEpochMillis).coerceAtLeast(0L)
        return mark.epochMillis + passed
    }

    private fun epochAtBootMillis(): Long =
        heldEpochAtBootMillis ?: (device.nowEpochMillis() - device.monotonicMillis())

    private fun wallAheadMillis(): Long =
        heldEpochAtBootMillis?.let { device.nowEpochMillis() - device.monotonicMillis() - it } ?: 0L
}
