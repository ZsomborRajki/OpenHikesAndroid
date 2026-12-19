package app.openhikes.core.testing

import app.openhikes.core.model.ArmedTrail
import app.openhikes.core.model.ArmedTrailStore

/**
 * In-memory [ArmedTrailStore], kept across a simulated reboot by handing the same instance to the
 * next tracker. [failsWrites] makes writes report failure and keep what was stored.
 */
class FakeArmedTrailStore(initial: ArmedTrail? = null) : ArmedTrailStore {
    @Volatile
    var stored: ArmedTrail? = initial
        private set

    @Volatile
    var failsWrites: Boolean = false

    @Volatile
    var writeCount: Int = 0
        private set

    override suspend fun read(): ArmedTrail? = stored

    override suspend fun write(armed: ArmedTrail?): Boolean {
        writeCount += 1
        if (failsWrites) return false
        stored = armed
        return true
    }
}
