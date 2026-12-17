package app.openhikes.core.testing

import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.model.SharedHikeLinkSource
import app.openhikes.core.model.SharedHikeLoad
import kotlinx.coroutines.CompletableDeferred

/**
 * A [SharedHikeLinkSource] that never touches the network: each link answers what a test seeded
 * for it, and an unseeded one answers [SharedHikeLoad.NotFound], as the site does. While [gate] is
 * set, every load waits for it, so a test can hold a slow answer open and look at the screen.
 */
class FakeSharedHikeLinkSource(answers: Map<SharedHikeLinkId, SharedHikeLoad> = emptyMap()) : SharedHikeLinkSource {
    private val answers = answers.toMutableMap()
    private val asked = mutableListOf<SharedHikeLinkId>()

    /** Completed by the test to let waiting loads answer. */
    var gate: CompletableDeferred<Unit>? = null

    /** Every id asked for, in order. */
    val requests: List<SharedHikeLinkId>
        get() = synchronized(asked) { asked.toList() }

    fun answer(id: SharedHikeLinkId, load: SharedHikeLoad) {
        synchronized(answers) { answers[id] = load }
    }

    override suspend fun load(id: SharedHikeLinkId): SharedHikeLoad {
        synchronized(asked) { asked += id }
        gate?.await()
        return synchronized(answers) { answers[id] } ?: SharedHikeLoad.NotFound
    }
}
