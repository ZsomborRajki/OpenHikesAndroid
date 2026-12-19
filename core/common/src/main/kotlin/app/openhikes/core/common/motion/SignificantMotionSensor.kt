package app.openhikes.core.common.motion

/**
 * Seam over the phone's significant-motion sensor, so tests can play movement without one.
 *
 * The sensor fires when the phone starts moving in a way that may change where it is (walking,
 * cycling, riding in a car) and stays quiet for a phone in the pocket of someone sitting still. It
 * says nothing about which kind of movement it was.
 */
interface SignificantMotionSensor {
    fun interface Listener {
        fun onMovement()
    }

    /**
     * Reports each movement to [listener] until it is stopped, in place of any listener before
     * it; `false` when the phone has no such sensor.
     */
    fun start(listener: Listener): Boolean

    /** Stops reporting to [listener], if it is still the one listening. */
    fun stop(listener: Listener)
}
