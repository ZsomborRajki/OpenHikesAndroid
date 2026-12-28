package app.openhikes.core.map

import app.openhikes.releasetest.JourneySettings
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class JourneySettingsTest {
    @Test
    fun restoresEveryCombinationIncludingWifiInAirplaneMode() {
        for (airplane in listOf("0", "1")) {
            for (wifi in if (airplane == "0") listOf("0", "1") else listOf("0", "2", "3")) {
                for (location in listOf("true", "false")) {
                    val phone = Phone(airplane, wifi, location)
                    val settings = phone.settings()
                    settings.use {
                        it.start()
                        assertThat(phone.airplane).isEqualTo("1")
                        assertThat(phone.wifi).isIn(listOf("0", "3"))
                        assertThat(phone.location).isEqualTo("true")
                    }
                    phone.awaitRestored(settings)
                }
            }
        }
    }

    @Test
    fun anUnreadableSettingStopsBeforeAnyChange() {
        val phone = Phone(location = "Permission denied")
        assertThrows(IllegalArgumentException::class.java) {
            phone.settings().use { it.start() }
        }
        assertThat(phone.changes).isEmpty()
    }

    @Test
    fun restoresAfterEachPartialSetupEvenIfTheCommandTookEffectBeforeFailing() {
        for (step in 1..3) {
            val phone = Phone(preference = "1")
            val settings = phone.settings { command ->
                val previous = phone.changes.size
                phone.run(command).also { check(previous == phone.changes.size || phone.changes.size != step) }
            }
            assertThrows(IllegalStateException::class.java) { settings.use { it.start() } }
            phone.awaitRestored(settings)
        }
    }

    @Test
    fun locationFailureDoesNotSkipRadioRecovery() {
        val phone = Phone()
        val settings = phone.settings { command ->
            check(!command.startsWith("cmd location set-location-enabled false"))
            phone.run(command)
        }
        settings.start()
        assertThrows(IllegalStateException::class.java) { settings.close() }
        phone.deliverBroadcast()
        assertThat(phone.airplane).isEqualTo("0")
        assertThat(phone.wifi).isEqualTo("1")
        assertThat(settings.restored()).isFalse()
    }

    @Test
    fun automaticSuspensionDoesNotTeachAndroidToKeepWifiOn() {
        val phone = Phone()
        val settings = phone.settings()
        settings.use { it.start() }
        phone.awaitRestored(settings)
        assertThat(phone.changes.none { it.startsWith("svc wifi") }).isTrue()
    }

    @Test
    fun wifiOutsideAirplaneModeIsDisabledAndRestoredIndependently() {
        for (airplane in listOf("0", "1")) {
            val phone = Phone(airplane = airplane, radios = "cell,bluetooth,nfc")
            val settings = phone.settings()
            settings.use {
                it.start()
                assertThat(phone.airplane).isEqualTo("1")
                assertThat(phone.wifi).isEqualTo("0")
            }
            phone.awaitRestored(settings)
            assertThat(phone.changes.filter { it.startsWith("svc wifi") })
                .containsExactly("svc wifi disable", "svc wifi enable").inOrder()
        }
    }

    private class Phone(
        var airplane: String = "0",
        var wifi: String = "1",
        var location: String = "false",
        var preference: String = "null",
        val radios: String = "null"
    ) {
        val changes = mutableListOf<String>()
        private val tracksMode = radios == "null" || "wifi" in radios
        private var tracked = if (tracksMode) airplane else "0"

        fun settings(shell: (String) -> String = ::run) = JourneySettings(shell) { ready ->
            check(ready() || ready())
        }

        fun awaitRestored(settings: JourneySettings) {
            deliverBroadcast()
            assertThat(settings.restored()).isTrue()
        }

        // The global mode changes before Wi-Fi processes the broadcast.
        fun deliverBroadcast() {
            if (tracksMode && tracked != airplane) {
                tracked = airplane
                if (airplane == "1" && wifi == "1") wifi = if (preference == "1") "2" else "3"
                if (airplane == "0" && wifi in listOf("2", "3")) wifi = "1"
            }
        }

        fun run(command: String): String = when (command) {
            "am get-current-user" -> "10"
            "settings get global airplane_mode_on" -> airplane
            "settings get global airplane_mode_radios" -> radios
            "settings get global wifi_on" -> wifi.also { deliverBroadcast() }
            "settings --user 10 get secure wifi_apm_state" -> preference
            "cmd location is-location-enabled --user 10" -> location
            else -> change(command)
        }

        private fun change(command: String): String {
            when (command) {
                "cmd location set-location-enabled true --user 10" -> location = "true"
                "cmd location set-location-enabled false --user 10" -> location = "false"
                "cmd connectivity airplane-mode enable" -> airplane = "1"
                "cmd connectivity airplane-mode disable" -> airplane = "0"
                "svc wifi enable" -> {
                    wifi = if (tracked == "1") "2" else "1"
                    if (tracked == "1") preference = "1"
                }
                "svc wifi disable" -> {
                    wifi = "0"
                    if (tracked == "1") preference = "0"
                }
                "settings --user 10 delete secure wifi_apm_state" -> preference = "null"
                else -> error(command)
            }
            changes += command
            return ""
        }
    }
}
