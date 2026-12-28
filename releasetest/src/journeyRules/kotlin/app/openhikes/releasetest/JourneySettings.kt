package app.openhikes.releasetest

/**
 * Airplane mode cuts cellular service without touching the user's mobile-data preference.
 * Android's WifiSettingsStore responds asynchronously. From enabled (1), Wi-Fi either
 * suspends (3) or stays on (2). Wi-Fi excluded from the airplane policy stays enabled (1).
 * Let Android undo suspension itself. Undo an explicit toggle while still in airplane mode.
 * A toggle just after leaving it can race Wi-Fi's mode tracker and teach Android to keep
 * Wi-Fi on next time.
 */
class JourneySettings(private val shell: (String) -> String, private val await: (() -> Boolean) -> Unit) :
    AutoCloseable {
    private var original: Switches? = null
    private var disabledWifiState: String? = null

    fun start(): Map<String, String> {
        val before = read()
        val tracksAirplaneMode = before.wifi == "1" && wifiFollowsAirplaneMode()
        original = before
        val replies = mutableMapOf<String, String>()
        fun run(command: String) {
            replies[command] = shell(command)
        }
        if (!before.airplane) run("cmd connectivity airplane-mode enable")
        if (tracksAirplaneMode) await { wifi() in listOf("2", "3") }
        val wifiInAirplaneMode = wifi()
        if (wifiInAirplaneMode == "1" || wifiInAirplaneMode == "2") {
            disabledWifiState = wifiInAirplaneMode
            run("svc wifi disable")
            await { wifi() == "0" }
        }
        if (!before.location) run("cmd location set-location-enabled true --user ${before.user}")
        return replies
    }

    override fun close() {
        val before = original ?: return
        try {
            if (!before.location) shell("cmd location set-location-enabled false --user ${before.user}")
        } finally {
            try {
                disabledWifiState?.let { restoreWifi(before, it) }
            } finally {
                if (!before.airplane) shell("cmd connectivity airplane-mode disable")
            }
        }
    }

    private fun restoreWifi(before: Switches, expected: String) {
        try {
            shell("svc wifi enable")
            await { wifi() == expected }
        } finally {
            if (preference(before.user) != before.preference) {
                val change = if (before.preference == "null") {
                    "delete secure wifi_apm_state"
                } else {
                    "put secure wifi_apm_state ${before.preference}"
                }
                shell("settings --user ${before.user} $change")
            }
        }
    }

    fun restored(): Boolean = original?.let { it == read() } ?: true

    private fun wifiFollowsAirplaneMode(): Boolean {
        val radios = shell("settings get global airplane_mode_radios")
        return radios == "null" || "wifi" in radios
    }

    private fun wifi() = shell("settings get global wifi_on").also { check(it in listOf("0", "1", "2", "3")) }

    private fun preference(user: UInt) = shell("settings --user $user get secure wifi_apm_state").also {
        check(it in listOf("0", "1", "null"))
    }

    private fun read(): Switches {
        val user = shell("am get-current-user").toUInt()
        return Switches(
            user,
            airplane = when (val value = shell("settings get global airplane_mode_on")) {
                "0" -> false
                "1" -> true
                else -> error("Cannot read airplane mode: $value")
            },
            wifi = wifi(),
            preference = preference(user),
            location = shell("cmd location is-location-enabled --user $user").toBooleanStrict()
        )
    }

    private data class Switches(
        val user: UInt,
        val airplane: Boolean,
        val wifi: String,
        val preference: String,
        val location: Boolean
    )
}
