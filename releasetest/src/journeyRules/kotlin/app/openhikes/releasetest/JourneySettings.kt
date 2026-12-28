package app.openhikes.releasetest

/**
 * Save every switch before changing any. Airplane mode cuts cellular service without touching
 * the user's mobile-data preference (which may differ per SIM). Turn off Wi-Fi before entering
 * airplane mode so the journey doesn't teach Android a new Wi-Fi preference for airplane mode.
 * Restore airplane mode first of the radios, since changing it can itself switch Wi-Fi.
 */
class JourneySettings(private val shell: (String) -> String) : AutoCloseable {
    private var original: Switches? = null

    fun start(): Map<String, String> {
        val before = read()
        original = before
        val commands = buildList {
            if (before.wifi) add("svc wifi disable")
            if (!before.airplane) add("cmd connectivity airplane-mode enable")
            if (!before.location) add("cmd location set-location-enabled true --user ${before.user}")
        }
        return commands.associateWith(shell)
    }

    override fun close() {
        val before = original ?: return
        try {
            if (!before.location) shell("cmd location set-location-enabled false --user ${before.user}")
        } finally {
            try {
                if (!before.airplane) shell("cmd connectivity airplane-mode disable")
            } finally {
                if (before.wifi) shell("svc wifi enable")
            }
        }
    }

    fun restored(): Boolean = original?.let { it == read() } ?: true

    private fun read(): Switches {
        val user = shell("am get-current-user").toUInt()
        return Switches(
            user,
            airplane = shell("settings get global airplane_mode_on").toSwitch(),
            // Android also stores enabled in airplane mode (2) and disabled by airplane mode (3).
            wifi = when (val value = shell("settings get global wifi_on")) {
                "2" -> true
                "3" -> false
                else -> value.toSwitch()
            },
            location = shell("cmd location is-location-enabled --user $user").toBooleanStrict()
        )
    }

    private fun String.toSwitch() = when (this) {
        "0" -> false
        "1" -> true
        else -> error("Cannot read device setting: $this")
    }

    private data class Switches(val user: UInt, val airplane: Boolean, val wifi: Boolean, val location: Boolean)
}
