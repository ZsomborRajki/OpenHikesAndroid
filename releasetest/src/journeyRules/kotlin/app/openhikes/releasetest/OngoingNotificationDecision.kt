package app.openhikes.releasetest

/** Outcome of inspecting `dumpsys notification --noredact` for the recording foreground service. */
sealed interface OngoingNotificationVerdict {
    /** The active recording notification matches the OS-level contract. */
    data object Valid : OngoingNotificationVerdict

    /** The notification is missing or violates the OS-level contract. */
    data class Invalid(val reason: String) : OngoingNotificationVerdict
}

/**
 * Parses `dumpsys notification --noredact` output for the recording foreground service notification.
 *
 * - Every supported Android version (API 35, 36, 37) must post an active ongoing foreground-service
 *   notification on the recording channel with [FLAG_ONGOING_EVENT] and [FLAG_FOREGROUND_SERVICE].
 * - Android 15 (API 35) has no Live Updates promotion APIs, so the notification must stay an
 *   ordinary ongoing notification without `android.requestPromotedOngoing=true` or
 *   [FLAG_PROMOTED_ONGOING].
 * - Android 16+ (API 36, 37) may request promotion, but tests never require Android to grant it.
 */
object OngoingNotificationDecision {
    const val ANDROID_16_API = 36
    const val FLAG_ONGOING_EVENT = 0x2
    const val FLAG_FOREGROUND_SERVICE = 0x40
    const val FLAG_PROMOTED_ONGOING = 0x40000

    private val RECORD_HEADER = Regex("""NotificationRecord\([^)]*pkg=([^\s)]+)[^)]*id=(-?\d+)""")
    private val CHANNEL_PATTERN = Regex("""channel=([^\s,)"]+)""")
    private val FLAGS_PATTERN = Regex("""flags=(?:0x)?([0-9a-fA-F]+)""")
    private val REQUEST_PROMOTED_TRUE = Regex("""android\.requestPromotedOngoing\s*=\s*(?:Boolean\s*\(\s*)?true""")

    fun check(
        dumpsysOutput: String,
        packageName: String,
        notificationId: Int,
        channelId: String,
        apiLevel: Int
    ): OngoingNotificationVerdict {
        val matching = parseRecords(dumpsysOutput).firstOrNull { record ->
            record.packageName == packageName && record.notificationId == notificationId
        }
        val flags = matching?.flags
        return when {
            matching == null -> OngoingNotificationVerdict.Invalid(
                "No active NotificationRecord for $packageName id=$notificationId"
            )
            matching.channelId != channelId -> OngoingNotificationVerdict.Invalid(
                "Expected recording channel $channelId but found ${matching.channelId ?: "none"}"
            )
            flags == null -> OngoingNotificationVerdict.Invalid(
                "Could not parse notification flags for $packageName"
            )
            (flags and FLAG_ONGOING_EVENT) == 0 || (flags and FLAG_FOREGROUND_SERVICE) == 0 ->
                OngoingNotificationVerdict.Invalid(
                    "Notification for $packageName is not an ongoing foreground-service notification " +
                        "(flags=0x${flags.toString(HEX_RADIX)})"
                )
            apiLevel < ANDROID_16_API &&
                (matching.requestsPromotedOngoing || (flags and FLAG_PROMOTED_ONGOING) != 0) ->
                OngoingNotificationVerdict.Invalid(
                    "API $apiLevel must post an ordinary ongoing notification without promotion " +
                        "(flags=0x${flags.toString(HEX_RADIX)}, requestPromoted=${matching.requestsPromotedOngoing})"
                )
            else -> OngoingNotificationVerdict.Valid
        }
    }

    private fun parseRecords(dumpsysOutput: String): List<ParsedNotificationRecord> {
        val lines = dumpsysOutput.lines()
        val blocks = mutableListOf<Pair<MatchResult, StringBuilder>>()
        for (line in lines) {
            val header = RECORD_HEADER.find(line)
            if (header != null) {
                blocks += header to StringBuilder(line).append('\n')
            } else if (blocks.isNotEmpty()) {
                blocks.last().second.append(line).append('\n')
            }
        }
        return blocks.map { (header, bodyBuilder) ->
            val body = bodyBuilder.toString()
            val pkg = header.groupValues[1]
            val id = header.groupValues[2].toInt()
            val channel = CHANNEL_PATTERN.find(body)?.groupValues?.get(1)
            val flags = FLAGS_PATTERN.find(body)?.groupValues?.get(1)?.toIntOrNull(HEX_RADIX)
            val requestsPromoted = REQUEST_PROMOTED_TRUE.containsMatchIn(body)
            ParsedNotificationRecord(
                packageName = pkg,
                notificationId = id,
                channelId = channel,
                flags = flags,
                requestsPromotedOngoing = requestsPromoted
            )
        }
    }

    private data class ParsedNotificationRecord(
        val packageName: String,
        val notificationId: Int,
        val channelId: String?,
        val flags: Int?,
        val requestsPromotedOngoing: Boolean
    )

    private const val HEX_RADIX = 16
}
