package app.openhikes.core.testing.android

import app.openhikes.core.location.HikeReminderNotifier
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeReminder
import app.openhikes.core.model.HikeReminderKind
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred

/**
 * Deterministic [HikeReminderNotifier] fake recording posted and withdrawn hike reminders,
 * with configurable permission, refusal counts, and async gating for concurrency tests.
 */
@Singleton
class FakeHikeReminderNotifier @Inject constructor() : HikeReminderNotifier {
    data class PostedReminder(val reminder: HikeReminder, val distanceUnit: DistanceUnit, val timeZoneId: String?)

    private val lock = Any()

    @Volatile
    var isAuthorized: Boolean = true

    @Volatile
    var canPostGate: CompletableDeferred<Unit>? = null

    @Volatile
    var postGate: CompletableDeferred<Unit>? = null

    var canPostChecks: Int = 0
        private set

    var refuseNextPosts: Int = 0
    var refusedPostCount: Int = 0
        private set

    private val postedRecords = ArrayList<PostedReminder>()
    private val withdrawnKinds = ArrayList<HikeReminderKind>()

    val posted: List<PostedReminder>
        get() = synchronized(lock) { postedRecords.toList() }

    val postedReminders: List<HikeReminder>
        get() = synchronized(lock) { postedRecords.map { it.reminder } }

    val postedKinds: List<HikeReminderKind>
        get() = synchronized(lock) { postedRecords.map { it.reminder.kind } }

    val withdrawn: List<HikeReminderKind>
        get() = synchronized(lock) { withdrawnKinds.toList() }

    override suspend fun canPost(): Boolean {
        synchronized(lock) { canPostChecks += 1 }
        canPostGate?.await()
        return isAuthorized
    }

    override suspend fun post(reminder: HikeReminder, distanceUnit: DistanceUnit, timeZoneId: String?): Boolean {
        postGate?.await()
        return synchronized(lock) {
            if (!isAuthorized) {
                false
            } else if (refuseNextPosts > 0) {
                refuseNextPosts -= 1
                refusedPostCount += 1
                false
            } else {
                postedRecords.add(PostedReminder(reminder, distanceUnit, timeZoneId))
                true
            }
        }
    }

    override fun withdraw(kind: HikeReminderKind) {
        synchronized(lock) {
            withdrawnKinds.add(kind)
        }
    }

    fun reset() {
        synchronized(lock) {
            isAuthorized = true
            canPostGate = null
            postGate = null
            canPostChecks = 0
            refuseNextPosts = 0
            refusedPostCount = 0
            postedRecords.clear()
            withdrawnKinds.clear()
        }
    }
}
