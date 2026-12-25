package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecordingEnergyPolicyTest {
    @Test
    fun recordingSlowsForBatterySaverOrHeatAndFurtherWhenStationary() {
        val battery = RecordingEnergyPolicy.Conditions(isLowPowerModeEnabled = true)
        val hot = RecordingEnergyPolicy.Conditions(thermalSeverity = ThermalSeverity.SEVERE)
        assertThat(RecordingEnergyProfile.Precise.updateIntervalMillis).isEqualTo(1_000L)
        for (condition in listOf(battery, hot)) {
            assertThat(RecordingEnergyPolicy.profile(condition).updateIntervalMillis).isEqualTo(3_000L)
            val still = RecordingEnergyPolicy.profile(condition.copy(isStationary = true))
            assertThat(still.updateIntervalMillis).isEqualTo(5_000L)
        }
    }

    @Test
    fun resolvesCombinedBatteryThermalStationaryAndAutoPausedProfiles() {
        val precise = RecordingEnergyPolicy.profile(RecordingEnergyPolicy.Conditions())
        assertThat(precise).isEqualTo(RecordingEnergyProfile.Precise)

        // Moderate thermal pressure keeps the normal interval
        val warm = RecordingEnergyPolicy.profile(
            RecordingEnergyPolicy.Conditions(thermalSeverity = ThermalSeverity.MODERATE)
        )
        assertThat(warm).isEqualTo(RecordingEnergyProfile.Precise)

        // Low power + severe thermal pressure + auto-paused prioritizes auto-paused notice
        val degraded = RecordingEnergyPolicy.profile(
            RecordingEnergyPolicy.Conditions(
                isLowPowerModeEnabled = true,
                thermalSeverity = ThermalSeverity.SEVERE,
                isStationary = true,
                isAutoPaused = true
            )
        )
        assertThat(degraded.name).isEqualTo("low-power+thermal+auto-paused")
        assertThat(degraded.updateIntervalMillis).isEqualTo(5_000L)
        assertThat(degraded.reason).isEqualTo(RecordingEnergyReason.AUTO_PAUSED)
    }
}
