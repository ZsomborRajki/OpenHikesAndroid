package app.openhikes.core.common

/**
 * Classifies an Overpass HTTP `200` JSON `remark` so every caller applies one provider wait policy:
 * explicit quota refusals take the full quota cooldown, busy or aborted queries take a shorter
 * busy cooldown, and other remarks (such as syntax errors) fail as unavailable without waiting.
 */
enum class OverpassRemarkKind {
    QUOTA_REFUSED,
    BUSY_OR_ABORTED,
    OTHER;

    companion object {
        private val QUOTA_MARKERS = listOf("too many", "rate limit", "rate_limit", "rate-limit", "quota")
        private val BUSY_MARKERS = listOf(
            "busy",
            "timeout",
            "timed out",
            "out of memory",
            "runtime error",
            "overload",
            "dispatcher"
        )

        fun classify(remark: String): OverpassRemarkKind {
            val lower = remark.lowercase()
            return when {
                QUOTA_MARKERS.any(lower::contains) -> QUOTA_REFUSED
                BUSY_MARKERS.any(lower::contains) -> BUSY_OR_ABORTED
                else -> OTHER
            }
        }
    }
}
