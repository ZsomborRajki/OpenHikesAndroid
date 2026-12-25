package app.openhikes.core.model

/**
 * Device thermal pressure coarsened to platform-agnostic severity levels.
 */
enum class ThermalSeverity {
    NOMINAL,
    LIGHT,
    MODERATE,
    SEVERE,
    CRITICAL
}

/**
 * Reason the active recording location request stepped back from [RecordingEnergyProfile.Precise].
 */
enum class RecordingEnergyReason {
    AUTO_PAUSED,
    LOW_POWER_AND_HOT,
    LOW_POWER,
    THERMAL,
    STATIONARY,
    PAUSED_WATCH
}

/**
 * GPS update interval for a recording phase. Accuracy stays high throughout.
 *
 * @property endsAtElapsedMillis when the platform itself ends the updates, on the device's elapsed
 * realtime, asleep or awake; `null` for updates that run until they are stopped.
 */
data class RecordingEnergyProfile(
    val name: String,
    val updateIntervalMillis: Long,
    val reason: RecordingEnergyReason? = null,
    val endsAtElapsedMillis: Long? = null
) {
    companion object {
        private const val WALKING_UPDATE_INTERVAL_MILLIS = 1_000L
        private const val PAUSED_WATCH_INTERVAL_MILLIS = 30_000L

        val Precise = RecordingEnergyProfile(
            name = "precise",
            updateIntervalMillis = WALKING_UPDATE_INTERVAL_MILLIS,
            reason = null
        )

        val PausedWatch = RecordingEnergyProfile(
            name = "paused-watch",
            updateIntervalMillis = PAUSED_WATCH_INTERVAL_MILLIS,
            reason = RecordingEnergyReason.PAUSED_WATCH
        )
    }
}

/**
 * Spaces GPS updates according to Battery Saver, thermal state, stillness and Auto-Pause.
 */
object RecordingEnergyPolicy {
    private const val CONSERVING_UPDATE_INTERVAL_MILLIS = 3_000L
    private const val STATIONARY_UPDATE_INTERVAL_MILLIS = 5_000L

    data class Conditions(
        val isLowPowerModeEnabled: Boolean = false,
        val thermalSeverity: ThermalSeverity = ThermalSeverity.NOMINAL,
        val isStationary: Boolean = false,
        val isAutoPaused: Boolean = false
    )

    fun conserves(thermalSeverity: ThermalSeverity): Boolean =
        thermalSeverity == ThermalSeverity.SEVERE || thermalSeverity == ThermalSeverity.CRITICAL

    fun profile(conditions: Conditions): RecordingEnergyProfile {
        val lowPower = conditions.isLowPowerModeEnabled
        val hot = conserves(conditions.thermalSeverity)
        val conserving = lowPower || hot
        val standsStill = conditions.isStationary || conditions.isAutoPaused

        val interval = when {
            standsStill -> STATIONARY_UPDATE_INTERVAL_MILLIS
            conserving -> CONSERVING_UPDATE_INTERVAL_MILLIS
            else -> RecordingEnergyProfile.Precise.updateIntervalMillis
        }
        val components = buildList {
            if (lowPower) add("low-power")
            if (hot) add("thermal")
            if (conditions.isAutoPaused) {
                add("auto-paused")
            } else if (conditions.isStationary) {
                add("stationary")
            }
        }
        val name = if (components.isEmpty()) "precise" else components.joinToString(separator = "+")
        return RecordingEnergyProfile(
            name = name,
            updateIntervalMillis = interval,
            reason = resolveReason(lowPower, hot, conditions.isStationary, conditions.isAutoPaused)
        )
    }

    private fun resolveReason(
        lowPower: Boolean,
        hot: Boolean,
        stationary: Boolean,
        autoPaused: Boolean
    ): RecordingEnergyReason? = when {
        autoPaused -> RecordingEnergyReason.AUTO_PAUSED
        lowPower && hot -> RecordingEnergyReason.LOW_POWER_AND_HOT
        lowPower -> RecordingEnergyReason.LOW_POWER
        hot -> RecordingEnergyReason.THERMAL
        stationary -> RecordingEnergyReason.STATIONARY
        else -> null
    }
}
