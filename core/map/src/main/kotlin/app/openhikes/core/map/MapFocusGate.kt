package app.openhikes.core.map

import app.openhikes.core.model.MapActivity
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the hiker has in front of them, as far as work finishing in the background is concerned:
 * the shell's back stack from the root up ([screens]), whether the hiker is searching for something
 * (Search holding a query), and whether the home sheet lists community trails.
 *
 * Sheet height, the camera and the window's size are left out on purpose: panning the map, raising
 * the sheet or turning the phone is the hiker looking at the same thing, not choosing another.
 */
data class MapFocus(val screens: List<Any>, val isSearching: Boolean = false, val isBrowsingCommunity: Boolean = false)

/**
 * A moment a hiker asked for something that wants the map when it is ready, such as a GPX file
 * they picked or opened from another app or a place they searched for, and the recording or walk
 * under way then ([underWay]); see [MapFocusGate.claim].
 */
data class MapFocusToken(val revision: Long, val underWay: MapActivity?)

/**
 * Whether work a hiker asked for a moment ago may still take the map when it finishes, or a newer
 * choice of theirs has taken it since.
 *
 * Every change of [MapFocus] the shell reports is a newer choice: opening another hike, a searched
 * place or a dropped pin, a community trail or Trail Maker, searching, Back. So is each new
 * [claim], which makes a second import newer than the first, and a choice the shell has yet to act
 * on ([noteChoice]): a link opened from outside, a trail tapped on the map, a question the hiker
 * asked for. A token stays good only while nothing newer has happened, so at most one token is ever
 * current.
 *
 * The shell reports a change only once it has drawn it, a frame after the tap. [claim] and [holds]
 * therefore first ask the shell what it shows at that moment ([follow]), so a tap in that frame is
 * never missed, and what was on screen before a claim is never counted against it afterwards.
 *
 * A recording or a walk that starts, or one that takes the place of another, is a newer choice
 * too. It is compared from the controllers' own state, which callers pass to [claim] and [holds],
 * rather than reported by the shell: the shell learns of it only once it draws again, which may be
 * after a file opened while OpenHikes was out of sight has already been claimed. One that ends is
 * not: a walk ends by itself when it reaches its end or has been left too long, and an end the
 * hiker asks for moves the back stack anyway (to the saved hike or the walk's summary).
 *
 * This decides nothing about who owns the map: work allowed to take it still navigates the usual
 * way, and the deepest screen claims the map through [MapClaimCoordinator] as any other would.
 *
 * Kept for the life of the process, so a token taken before the activity is recreated is still
 * compared against the same back stack after it, and a rotation that restores an equal back stack
 * changes nothing.
 */
@Singleton
class MapFocusGate @Inject constructor() {
    private val revisionState = MutableStateFlow(0L)
    private var lastFocus: MapFocus? = null
    private var shell: (() -> MapFocus)? = null

    /** Moves on with every newer choice, for work that should stop once its token no longer holds. */
    val revision: StateFlow<Long> = revisionState.asStateFlow()

    /**
     * A new shell is starting with nothing restored: its first [observe] is where things start,
     * not a move away from what an earlier shell showed.
     */
    @Synchronized
    fun startFresh() {
        lastFocus = null
    }

    /** The shell on screen answers what it shows right now with [focus], until [unfollow]. */
    @Synchronized
    fun follow(focus: () -> MapFocus) {
        shell = focus
    }

    /** The shell that answered with [focus] is gone; one that has replaced it stays. */
    @Synchronized
    fun unfollow(focus: () -> MapFocus) {
        if (shell === focus) shell = null
    }

    /** The shell now shows [focus]; any change from the last one reported is a newer choice. */
    @Synchronized
    fun observe(focus: MapFocus) {
        val previous = lastFocus
        lastFocus = focus
        if (previous != null && previous != focus) advance()
    }

    /**
     * The hiker chose something the shell hasn't drawn yet, such as a link opened from outside or a
     * trail tapped on the map, or something [MapFocus] doesn't show, such as a question about Stop.
     */
    @Synchronized
    fun noteChoice() {
        advance()
    }

    /** Check whether the hiker moved on while a request was being validated, without taking focus. */
    @Synchronized
    fun currentRevision(): Long {
        askShell()
        return revisionState.value
    }

    /**
     * Records a new choice of the hiker's that wants the map once it is ready, made with [underWay]
     * recording or walking.
     */
    @Synchronized
    fun claim(underWay: MapActivity?): MapFocusToken {
        askShell()
        advance()
        return MapFocusToken(revisionState.value, underWay)
    }

    /**
     * Whether nothing newer than [token] has happened, with [underWay] recording or walking now, so
     * its work may still take the map: no recording or walk has started since, though one may have
     * ended.
     */
    @Synchronized
    fun holds(token: MapFocusToken, underWay: MapActivity?): Boolean {
        askShell()
        return token.revision == revisionState.value && (underWay == null || underWay == token.underWay)
    }

    private fun askShell() {
        shell?.let { observe(it()) }
    }

    private fun advance() {
        revisionState.value += 1
    }
}
