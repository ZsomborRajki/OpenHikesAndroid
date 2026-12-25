package app.openhikes.core.location

import app.openhikes.core.model.ArmedTrail

internal class RecordingArrivalNotifier : TrailArrivalNotifier {
    val notified = mutableListOf<ArmedTrail>()

    var showing: ArmedTrail? = null

    override fun notifyArrival(armed: ArmedTrail) {
        notified += armed
        showing = armed
    }

    override fun cancel() {
        showing = null
    }
}
