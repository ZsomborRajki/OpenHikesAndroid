package app.openhikes.feature.trailmaker

import app.openhikes.core.common.HikeTitle
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.data.TrailStopGround
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailStopTrail
import app.openhikes.core.model.TrailWaypoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * One lookup: which stop, and where it stood when it was asked about. A stop that is dragged keeps
 * its id and loses its name, so the moved stop is a new question, and an answer about the spot it
 * left is refused by the draft for a stop that no longer stands there.
 */
internal data class TrailStopQuestion(val waypointId: String, val coordinate: GeoCoordinate) {
    constructor(waypoint: TrailWaypoint) : this(waypoint.id, waypoint.coordinate)
}

/**
 * Names the Trail Maker stops nobody named, and measures how high every stop stands.
 *
 * ## Four places a name is looked for, in this order
 *
 * 1. **A named place within reach**, from the app's own place squares: the hut, the saddle, the
 *    spring. A neighbour names a spot on a hillside better than an address down the valley.
 * 2. **The platform geocoder's address**, only where the network policy lets it ask and only one
 *    standing close to the stop; see [StopPlaceSearchSource.reverseName].
 * 3. **The path or hiking route the stop is on**, from the trail graph already on the device.
 * 4. Nothing, and the row reads the stop's height instead; see [TrailStopLine].
 *
 * The first and third are [TrailStopGround]'s, and so is the height. None of them asks Overpass.
 *
 * ## One question at a time, and never twice for the same spot
 *
 * Questions go into a channel one coroutine reads, oldest first, so five stops put down in five
 * seconds are five questions in turn rather than a burst. A spot that has been answered, or
 * refused, is not asked about again: asking again on the next tap would spend a request per stop to
 * be told the same thing. Closing the maker ([clear]) forgets all of it.
 *
 * ## The path is asked about again, once its graph has come
 *
 * The trail graph is read only where the device already has it, and a stop usually goes down
 * before the leg that fetches its region. So a stop nothing named, whose graph was not there to
 * read, is asked about its path again when a leg that ends at it lands ([lookAgainForTrails]).
 *
 * ## What was learnt about a spot is kept
 *
 * A stop that moves loses its name and height. Moved back, it is a spot already asked about, so
 * what each spot answered is kept and handed to a stop that stands there without it.
 */
@Suppress("TooManyFunctions")
internal class TrailStopNamer(
    private val scope: CoroutineScope,
    private val geocoder: StopPlaceSearchSource,
    private val ground: TrailStopGround,
    private val onNamed: (TrailStopQuestion, String) -> Unit,
    private val onMeasured: (TrailStopQuestion, Double) -> Unit
) {
    private sealed interface Ask {
        data class Describe(val question: TrailStopQuestion, val wantsName: Boolean) : Ask

        data class Trail(val question: TrailStopQuestion) : Ask
    }

    private data class Known(val name: String? = null, val heightMeters: Double? = null)

    private var channel: Channel<Ask>? = null
    private var reader: Job? = null

    /** Every spot this namer is finished with: answered, or asked and refused. */
    private val settled = HashSet<TrailStopQuestion>()

    /** Handed to the reader and not yet asked, so a second call does not queue a spot twice. */
    private val waiting = HashSet<TrailStopQuestion>()

    /** Spots nothing named whose graph was not there to read, which the path may still name. */
    private val unnamed = HashSet<TrailStopQuestion>()

    /** Those asked about again and not yet answered, so two legs landing queue one question. */
    private val lookingAgain = HashSet<TrailStopQuestion>()

    /** Those a leg landed at while the second look was out: an empty answer is put again. */
    private val landedMeanwhile = HashSet<TrailStopQuestion>()

    private val known = HashMap<TrailStopQuestion, Known>()

    /**
     * Asks about every stop that has no name, or no height, and has not been asked about, and hands
     * over what is already known about the others. Called after each edit to the line, so one call
     * covers a tap, a restore, and a reorder alike, and after a save or a close that stopped.
     */
    fun nameUnnamed(waypoints: List<TrailWaypoint>) {
        remind(waypoints)
        val wanted = waypoints
            .filter { it.name.isEmpty() || (ground.isAvailable && it.heightMeters == null) }
            .map { TrailStopQuestion(it) to it.name.isEmpty() }
            .filter { (question, _) -> question !in settled && question !in waiting }
        if (wanted.isEmpty()) return
        val asks = channel ?: startReading()
        for ((question, wantsName) in wanted) {
            waiting += question
            asks.trySend(Ask.Describe(question, wantsName))
        }
    }

    /**
     * Asks again what path the unnamed stops at either end of [ends] are on: that leg has just
     * landed, and its graph may be the one their first look did not find.
     */
    fun lookAgainForTrails(waypoints: List<TrailWaypoint>, ends: TrailLegEnds) {
        if (!ground.isAvailable || unnamed.isEmpty()) return
        val again = waypoints
            .filter { it.name.isEmpty() && (it.coordinate == ends.start || it.coordinate == ends.end) }
            .map(::TrailStopQuestion)
            .filter { it in unnamed }
        if (again.isEmpty()) return
        val asks = channel ?: startReading()
        for (question in again) {
            if (lookingAgain.add(question)) {
                asks.trySend(Ask.Trail(question))
            } else {
                landedMeanwhile += question
            }
        }
    }

    /**
     * Forgets everything in flight and everything asked: what ends with a saved or discarded drawing,
     * and with the screen. Not what a save that may still be refused does.
     * Reopening a drawing whose lookups failed in a tunnel is a hiker who has plausibly moved, so
     * one more attempt per stop per opening is a bound the hiker sets.
     */
    fun clear() {
        channel?.close()
        channel = null
        reader?.cancel()
        reader = null
        settled.clear()
        waiting.clear()
        unnamed.clear()
        lookingAgain.clear()
        landedMeanwhile.clear()
        known.clear()
    }

    private fun remind(waypoints: List<TrailWaypoint>) {
        for (waypoint in waypoints) {
            val question = TrailStopQuestion(waypoint)
            val answer = known[question] ?: continue
            val name = answer.name
            val height = answer.heightMeters
            if (waypoint.name.isEmpty() && name != null) onNamed(question, name)
            if (waypoint.heightMeters == null && height != null) onMeasured(question, height)
        }
    }

    private fun startReading(): Channel<Ask> {
        val asks = Channel<Ask>(Channel.UNLIMITED)
        channel = asks
        reader = scope.launch {
            for (ask in asks) {
                when (ask) {
                    is Ask.Describe -> describe(ask.question, ask.wantsName)
                    is Ask.Trail -> nameByTrail(ask.question)
                }
            }
        }
        return asks
    }

    private suspend fun describe(question: TrailStopQuestion, wantsName: Boolean) {
        // Settled before the answer: a refusal leaves the spot as finished-with as an answer does,
        // and a call arriving mid-request does not queue it again.
        waiting -= question
        settled += question
        if (wantsName) {
            val found = name(question.coordinate)
            currentCoroutineContext().ensureActive()
            if (found.name != null) {
                known[question] = (known[question] ?: Known()).copy(name = found.name)
                onNamed(question, found.name)
            } else if (found.pathIsUnread) {
                unnamed += question
            }
        }
        if (ground.isAvailable) {
            val height = ground.height(question.coordinate)?.takeIf { it.isFinite() }
            currentCoroutineContext().ensureActive()
            if (height != null) {
                known[question] = (known[question] ?: Known()).copy(heightMeters = height)
                onMeasured(question, height)
            }
        }
    }

    private data class Found(val name: String?, val pathIsUnread: Boolean = false)

    private suspend fun name(coordinate: GeoCoordinate): Found {
        val place = if (ground.isAvailable) HikeTitle.bounded(ground.placeName(coordinate)) else null
        val address = place ?: HikeTitle.bounded(geocoder.reverseName(coordinate))
        return when {
            address != null -> Found(address)
            !ground.isAvailable -> Found(null)
            else -> when (val trail = ground.trail(coordinate)) {
                is TrailStopTrail.Named -> Found(HikeTitle.bounded(trail.name))
                TrailStopTrail.Unread -> Found(null, pathIsUnread = true)
                TrailStopTrail.Unnamed -> Found(null)
            }
        }
    }

    private suspend fun nameByTrail(question: TrailStopQuestion) {
        val answer = ground.trail(question.coordinate)
        currentCoroutineContext().ensureActive()
        lookingAgain -= question
        val landed = landedMeanwhile.remove(question)
        when (answer) {
            TrailStopTrail.Unread -> if (landed && lookingAgain.add(question)) {
                // A leg landed while this look was out, and its graph may have come after it.
                channel?.trySend(Ask.Trail(question))
            }
            TrailStopTrail.Unnamed -> unnamed -= question
            is TrailStopTrail.Named -> {
                unnamed -= question
                val name = HikeTitle.bounded(answer.name) ?: return
                known[question] = (known[question] ?: Known()).copy(name = name)
                onNamed(question, name)
            }
        }
    }
}
