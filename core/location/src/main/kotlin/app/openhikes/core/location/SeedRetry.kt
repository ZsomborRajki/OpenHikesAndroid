package app.openhikes.core.location

import app.openhikes.core.model.RecordingSeed

/**
 * Keeps the seed of a *Record Instead* whose start failed, for the recording screen that asked to
 * try again ([RecordingController.unclaimedSeed]).
 *
 * That screen may close, or a walk start, while the start is still under way, which then fails later
 * and on another thread. So the order things were asked for in decides, not the one the engine comes
 * to them in: a seed is kept only while nothing was let go of since its start was asked for.
 */
internal class SeedRetry {
    private var letGoes = 0

    @get:Synchronized
    var seed: RecordingSeed? = null
        private set

    /** Marks the moment a start is asked for, before the engine comes to it. */
    @Synchronized
    fun markAsked(): Int = letGoes

    @Synchronized
    fun keep(seed: RecordingSeed, askedAt: Int) {
        if (askedAt == letGoes) this.seed = seed
    }

    @Synchronized
    fun forget() {
        seed = null
    }

    /** Lets go of every seed whose start was asked for before now, also of one yet to fail. */
    @Synchronized
    fun letGo() {
        letGoes += 1
        seed = null
    }
}
