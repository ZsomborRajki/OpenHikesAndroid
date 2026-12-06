package app.openhikes.core.model

/**
 * Tracks continuous stillness on a running recording from the accumulator's stationary flag and
 * suggests pausing once per stop after [HikeReminderPolicy.STILL_FOR_MILLIS] (15 minutes).
 */
data class StillnessWatch(private val stillSinceEpochMillis: Long? = null, private val hasReminded: Boolean = false) {
    fun observe(isStationary: Boolean, atEpochMillis: Long): Pair<StillnessWatch, Boolean> {
        if (!isStationary) {
            return StillnessWatch() to false
        }
        val since = stillSinceEpochMillis ?: atEpochMillis
        val armed = copy(stillSinceEpochMillis = since)
        return if (!hasReminded && (atEpochMillis - since) >= HikeReminderPolicy.STILL_FOR_MILLIS) {
            armed.copy(hasReminded = true) to true
        } else {
            armed to false
        }
    }

    fun retractReport(): StillnessWatch = copy(hasReminded = false)
}
