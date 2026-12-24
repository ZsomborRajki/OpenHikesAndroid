package app.openhikes.core.testing.android

import app.openhikes.core.location.AutoPauseReminderAlarm
import javax.inject.Inject
import javax.inject.Singleton

/** The one wake-up that waits, as Android keeps it. It never rings: a test sends the receiver what it would. */
@Singleton
class FakeAutoPauseReminderAlarm @Inject constructor() : AutoPauseReminderAlarm {
    @Volatile
    var waitsForElapsedMillis: Long? = null
        private set

    override fun schedule(atElapsedMillis: Long) {
        waitsForElapsedMillis = atElapsedMillis
    }

    override fun cancel() {
        waitsForElapsedMillis = null
    }
}
