package app.openhikes.core.location

import app.openhikes.core.model.RecordingSeed
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps the seed of a *Record Instead* whose start failed, for the recording screen that asked to
 * try again ([RecordingController.unclaimedSeed]).
 *
 * That screen may close, or a walk start, while the start is still under way, which then fails later
 * and on another thread. So the order things were asked for in decides, not the one the engine comes
 * to them in: a seed is good only while nothing was let go of since its start was asked for.
 */
internal class SeedRetry {
    private class Kept(val seed: RecordingSeed, val askedAt: Int)

    private val letGoes = AtomicInteger()

    @Volatile
    private var kept: Kept? = null

    val seed: RecordingSeed?
        get() = kept?.takeIf { it.askedAt == letGoes.get() }?.seed

    /** Marks the moment a start is asked for, before the engine comes to it. */
    fun markAsked(): Int = letGoes.get()

    fun keep(seed: RecordingSeed, askedAt: Int) {
        kept = Kept(seed, askedAt)
    }

    fun forget() {
        kept = null
    }

    /** Lets go of every seed whose start was asked for before now, also of one yet to fail. */
    fun letGo() {
        letGoes.incrementAndGet()
    }
}
