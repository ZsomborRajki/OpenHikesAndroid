package app.openhikes.core.model

import kotlinx.serialization.Serializable

/**
 * A moment by the phone's own count of time since it started, which locations are stamped with and
 * no change of the wall clock moves. It compares only with moments of the same start, [bootCount].
 */
@Serializable
data class DeviceMoment(val elapsedRealtimeMillis: Long, val bootCount: Int)
