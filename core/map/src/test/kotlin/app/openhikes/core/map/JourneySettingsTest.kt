package app.openhikes.core.map

import app.openhikes.releasetest.JourneySettings
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class JourneySettingsTest {
    @Test
    fun restoresEveryCombinationIncludingWifiInAirplaneMode() {
        for (airplane in listOf("0", "1")) {
            for (wifi in if (airplane == "0") listOf("0", "1") else listOf("2", "3")) {
                for (location in listOf("true", "false")) {
                    val phone = Phone(airplane, wifi, location)
                    val settings = JourneySettings(phone::run)
                    settings.use {
                        it.start()
                        assertThat(phone.airplane).isEqualTo("1")
                        assertThat(phone.wifi).isIn(listOf("0", "3"))
                        assertThat(phone.location).isEqualTo("true")
                    }
                    assertThat(settings.restored()).isTrue()
                }
            }
        }
    }

    @Test
    fun anUnreadableSettingStopsBeforeAnyChange() {
        val phone = Phone(location = "Permission denied")
        assertThrows(IllegalArgumentException::class.java) {
            JourneySettings(phone::run).use { it.start() }
        }
        assertThat(phone.changes).isEmpty()
    }

    @Test
    fun restoresAfterEachPartialSetupEvenIfTheCommandTookEffectBeforeFailing() {
        for (step in 1..3) {
            val phone = Phone()
            val settings = JourneySettings { command ->
                phone.run(command).also { check(phone.changes.size != step) }
            }
            assertThrows(IllegalStateException::class.java) { settings.use { it.start() } }
            assertThat(settings.restored()).isTrue()
        }
    }

    @Test
    fun locationFailureDoesNotSkipRadioRecovery() {
        val phone = Phone()
        val settings = JourneySettings { command ->
            check(!command.startsWith("cmd location set-location-enabled false"))
            phone.run(command)
        }
        settings.start()
        assertThrows(IllegalStateException::class.java) { settings.close() }
        assertThat(phone.airplane).isEqualTo("0")
        assertThat(phone.wifi).isEqualTo("1")
        assertThat(settings.restored()).isFalse()
    }

    private class Phone(var airplane: String = "0", var wifi: String = "1", var location: String = "false") {
        val changes = mutableListOf<String>()

        fun run(command: String): String = when (command) {
            "am get-current-user" -> "10"
            "settings get global airplane_mode_on" -> airplane
            "settings get global wifi_on" -> wifi
            "cmd location is-location-enabled --user 10" -> location
            else -> change(command)
        }

        private fun change(command: String): String {
            when (command) {
                "cmd location set-location-enabled true --user 10" -> location = "true"
                "cmd location set-location-enabled false --user 10" -> location = "false"
                "cmd connectivity airplane-mode enable" -> airplane = "1"
                "cmd connectivity airplane-mode disable" -> airplane = "0"
                "svc wifi enable" -> wifi = if (airplane == "1") "2" else "1"
                "svc wifi disable" -> wifi = "0"
                else -> error(command)
            }
            changes += command
            return ""
        }
    }
}
