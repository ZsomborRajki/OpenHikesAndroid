package app.openhikes.core.testing

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RecordingStartTownSource
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred

/**
 * Fake [RecordingStartTownSource] recording every start it was asked about.
 *
 * Answers [town] at once by default. [holdAnswers] makes each question wait until [release] (or
 * forever, as a trailhead with no signal does), so tests can stop a walk before the town is back
 * and then let a late answer land.
 */
class FakeRecordingStartTownSource(@Volatile var town: String? = null) : RecordingStartTownSource {
    val askedStarts: MutableList<GeoCoordinate> = CopyOnWriteArrayList()

    @Volatile
    var holdAnswers: Boolean = false

    @Volatile
    private var gate = CompletableDeferred<Unit>()

    override suspend fun townName(start: GeoCoordinate): String? {
        askedStarts.add(start)
        if (holdAnswers) gate.await()
        return town
    }

    /** Lets every held question answer with [answer]. */
    fun release(answer: String? = town) {
        town = answer
        gate.complete(Unit)
    }

    /** Back to answering at once with nothing asked, for a test that reuses one instance. */
    fun reset() {
        askedStarts.clear()
        holdAnswers = false
        town = null
        gate = CompletableDeferred()
    }
}
