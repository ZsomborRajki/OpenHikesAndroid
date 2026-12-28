package app.openhikes.core.testing

import app.openhikes.core.model.HikeLinkAnswer
import app.openhikes.core.model.HikeLinkKey
import app.openhikes.core.model.HikeLinkPublisher
import app.openhikes.core.model.SharedHikeLinkId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * A [HikeLinkPublisher] that keeps its links in memory by the site's own rules: a stopped link is
 * never filled again, and a stop succeeds for a link never saved. While [refusal] is set, every
 * request answers it, and [landsAnyway] lets a save reach the site although its answer was lost.
 * While [gate] is set, a save waits for it.
 */
class FakeHikeLinkPublisher : HikeLinkPublisher {
    private val saved = linkedMapOf<SharedHikeLinkId, ByteArray>()
    private val stoppedIds = mutableSetOf<SharedHikeLinkId>()

    @Volatile
    var refusal: HikeLinkAnswer? = null

    /** Individual stop failures while the site is otherwise reachable. */
    @Volatile
    var stopFailures: Map<SharedHikeLinkId, HikeLinkAnswer> = emptyMap()

    @Volatile
    var landsAnyway: Boolean = false

    /** Completed by the test to let waiting saves go on. */
    @Volatile
    var gate: CompletableDeferred<Unit>? = null

    private val isHolding = MutableStateFlow(false)

    /** How many requests were made, of either kind. */
    @Volatile
    var requestCount: Int = 0
        private set

    /** What each link anyone could open now holds, oldest first. */
    val open: Map<SharedHikeLinkId, ByteArray>
        get() = synchronized(saved) { saved.toMap() }

    /** Every link stopped so far. */
    val stopped: Set<SharedHikeLinkId>
        get() = synchronized(saved) { stoppedIds.toSet() }

    /** Returns once a save is waiting for [gate]. */
    suspend fun awaitHeldSave() {
        isHolding.first { it }
    }

    /** Takes [id] down as the site's owner would. */
    fun takeDown(id: SharedHikeLinkId) {
        synchronized(saved) {
            saved.remove(id)
            stoppedIds += id
        }
    }

    override suspend fun publish(key: HikeLinkKey, document: ByteArray): HikeLinkAnswer {
        gate?.let {
            isHolding.value = true
            it.await()
            isHolding.value = false
        }
        return synchronized(saved) {
            requestCount++
            val refused = refusal
            when {
                refused != null && !landsAnyway -> refused
                key.linkId in stoppedIds -> HikeLinkAnswer.GONE
                else -> {
                    saved[key.linkId] = document
                    refused ?: HikeLinkAnswer.DONE
                }
            }
        }
    }

    override suspend fun stop(key: HikeLinkKey): HikeLinkAnswer = synchronized(saved) {
        requestCount++
        val id = key.linkId
        refusal ?: stopFailures[id] ?: when (id) {
            in stoppedIds -> HikeLinkAnswer.GONE
            else -> {
                saved.remove(id)
                stoppedIds += id
                HikeLinkAnswer.DONE
            }
        }
    }
}
