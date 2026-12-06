package app.openhikes.core.model

/**
 * Tracks whether a followed trail's pace-calibrated finish estimate crosses civil dusk while
 * daylight remains (`now < civilDusk && finishAt > civilDusk`).
 *
 * Fires at most once per walk; polar-summer days with no civil dusk and times after dusk stay
 * quiet. Re-arms only on [reset] (new walk) or [retractReport] (refused notification delivery).
 */
data class DuskWatch(private val hasReported: Boolean = false) {
    fun observe(
        finishAtEpochMillis: Long,
        civilDuskEpochMillis: Long?,
        nowEpochMillis: Long
    ): Pair<DuskWatch, Boolean> {
        if (hasReported || !endsAfterDusk(finishAtEpochMillis, civilDuskEpochMillis, nowEpochMillis)) {
            return this to false
        }
        return copy(hasReported = true) to true
    }

    fun retractReport(): DuskWatch = copy(hasReported = false)

    fun reset(): DuskWatch = DuskWatch()

    companion object {
        fun endsAfterDusk(finishAtEpochMillis: Long, civilDuskEpochMillis: Long?, nowEpochMillis: Long): Boolean {
            val dusk = civilDuskEpochMillis ?: return false
            return nowEpochMillis < dusk && finishAtEpochMillis > dusk
        }
    }
}
