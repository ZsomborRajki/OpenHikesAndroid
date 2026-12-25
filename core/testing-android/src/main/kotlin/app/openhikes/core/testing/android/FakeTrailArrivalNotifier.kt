package app.openhikes.core.testing.android

import app.openhikes.core.location.TrailArrivalNotifier
import app.openhikes.core.model.ArmedTrail
import java.util.Collections

/** [TrailArrivalNotifier] that posts nothing and keeps every arrival it was asked to announce. */
class FakeTrailArrivalNotifier : TrailArrivalNotifier {
    val notified: MutableList<ArmedTrail> = Collections.synchronizedList(mutableListOf())

    @Volatile
    var showing: ArmedTrail? = null
        private set

    override fun notifyArrival(armed: ArmedTrail) {
        notified += armed
        showing = armed
    }

    override fun cancel() {
        showing = null
    }
}
