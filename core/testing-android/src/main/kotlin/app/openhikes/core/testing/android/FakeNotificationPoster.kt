package app.openhikes.core.testing.android

import android.app.Notification
import app.openhikes.core.location.NotificationPoster
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory [NotificationPoster] fake capturing posted Live Update notifications for assertions.
 */
@Singleton
class FakeNotificationPoster @Inject constructor() : NotificationPoster {
    // The engines post from another thread than the one a test reads on.
    private val posted = CopyOnWriteArrayList<Pair<Int, Notification>>()

    val postedNotifications: List<Pair<Int, Notification>>
        get() = posted.toList()

    var cancelCount: Int = 0
        private set

    var canPostPromoted: Boolean = true

    /** Off, whatever is posted is dropped, as Android does without the permission. */
    var allowsNotifications: Boolean = true
    private val showing = mutableSetOf<Int>()

    override fun canPostPromotedNotifications(): Boolean = canPostPromoted

    override fun post(notificationId: Int, notification: Notification) {
        if (!allowsNotifications) return
        posted.add(notificationId to notification)
        showing.add(notificationId)
    }

    override fun cancel(notificationId: Int) {
        cancelCount += 1
        showing.remove(notificationId)
    }

    override fun isShowing(notificationId: Int): Boolean = notificationId in showing

    fun reset() {
        posted.clear()
        cancelCount = 0
    }
}
