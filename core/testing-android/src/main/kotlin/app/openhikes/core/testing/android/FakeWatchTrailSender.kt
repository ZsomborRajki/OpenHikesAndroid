package app.openhikes.core.testing.android

import app.openhikes.core.data.WatchTrailSender
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WatchTrailSendOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * [WatchTrailSender] with no watch until a test puts one near. Each send waits for [answer], or
 * answers at once with [nextOutcome] when one is set.
 */
class FakeWatchTrailSender(isWatchNearby: Boolean = false) : WatchTrailSender {
    private val nearby = MutableStateFlow(isWatchNearby)
    private var pending: CompletableDeferred<WatchTrailSendOutcome>? = null

    override val isWatchNearby: StateFlow<Boolean> = nearby

    /** Answers every send at once when set. */
    var nextOutcome: WatchTrailSendOutcome? = null

    val sentHikeIds: MutableList<HikeId> = mutableListOf()

    fun setWatchNearby(value: Boolean) {
        nearby.value = value
    }

    /** Ends the send under way with [outcome]. */
    fun answer(outcome: WatchTrailSendOutcome) {
        pending?.complete(outcome)
    }

    override suspend fun send(hikeId: HikeId): WatchTrailSendOutcome {
        sentHikeIds += hikeId
        nextOutcome?.let { return it }
        val waiting = CompletableDeferred<WatchTrailSendOutcome>()
        pending = waiting
        return waiting.await()
    }
}
