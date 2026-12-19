package app.openhikes.core.testing

import app.openhikes.core.model.TrailArrivalWatch

/**
 * Fake [TrailArrivalWatch] standing in for the phone's background location deliveries: it only
 * records whether deliveries are asked for. Tests hand fixes to the tracker directly, as the
 * platform would through its broadcast.
 *
 * [refuses] makes the next requests fail, as a phone without a location provider does.
 */
class FakeTrailArrivalWatch(@Volatile var refuses: Boolean = false) : TrailArrivalWatch {
    @Volatile
    var isWatching: Boolean = false
        private set

    @Volatile
    var watchCount: Int = 0
        private set

    @Volatile
    var stopCount: Int = 0
        private set

    override fun watch(): Boolean {
        watchCount += 1
        isWatching = !refuses
        return !refuses
    }

    override fun stopWatching() {
        stopCount += 1
        isWatching = false
    }

    /** What a reboot does to the platform's registrations: they are gone, and nobody is told. */
    fun forgetRegistration() {
        isWatching = false
    }
}
