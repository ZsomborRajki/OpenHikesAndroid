package app.openhikes.core.data

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherFocus
import app.openhikes.core.model.WeatherFocusState
import app.openhikes.core.model.WeatherSubject

/**
 * Whose weather a followed walk warns about. The badge stays on what the hiker looks at, which can be
 * a place in another country, while a warning has to be about where they are: while the two differ,
 * [subjectBeside] is a second forecast, moved by the same rule as the badge's own
 * ([WeatherFocus.hikerMoved]). A recording never needs one, because it pins the badge to the hiker.
 *
 * Used from [DefaultWeatherRepository]'s command loop alone.
 */
internal class WalkerForecast {
    private var position: GeoCoordinate? = null
    private var own = WeatherFocusState()

    /** Whether the hiker, now at [to], went far enough for their own forecast to move. */
    fun moved(to: GeoCoordinate, shownWarningsCheck: WeatherAlertOrigin?): Boolean {
        position = to
        val (next, changed) = WeatherFocus.hikerMoved(own, to, shownWarningsCheck = shownWarningsCheck)
        own = next
        return changed
    }

    /** The hiker's own forecast, or `null` while [front] is about where they are or about to move there. */
    fun subjectBeside(front: WeatherFocusState, session: WeatherAlertSession): WeatherSubject? {
        val hiker = position?.takeIf { session is WeatherAlertSession.Walking } ?: return null
        val isInFront = WeatherFocus.followsHiker(front, hiker) || front.subject?.isAround(hiker) == true
        return if (isInFront) null else own.subject
    }

    /**
     * The forecasts whose warnings may interrupt during [session]: that on the [badge], where it is
     * about the hiker, and their own beside it, from what [cache] holds.
     */
    fun interruptingReadings(
        badge: WeatherBadgeState,
        front: WeatherFocusState,
        session: WeatherAlertSession,
        cache: Map<String, StoredWeatherReading>
    ): List<WeatherBadgeState.Reading> {
        val shown = (badge as? WeatherBadgeState.Reading)?.takeIf {
            it.subject == front.subject && mayInterrupt(it.subject, session)
        }
        val beside = subjectBeside(front, session)?.let { hiker ->
            cache[hiker.key]?.let { WeatherBadgeState.Reading(it.snapshotFor(hiker), hiker) }
        }
        return listOfNotNull(shown, beside)
    }

    /** The walk's own subjects, and any other forecast that is about where the hiker is. */
    private fun mayInterrupt(subject: WeatherSubject, session: WeatherAlertSession): Boolean {
        val isAroundHiker = position?.let { subject.isAround(it) } == true
        return session.covers(subject) || (session is WeatherAlertSession.Walking && isAroundHiker)
    }

    private fun WeatherSubject.isAround(hiker: GeoCoordinate): Boolean =
        RouteGeometry.distanceMeters(coordinate, hiker) < WeatherFocus.MOVEMENT_THRESHOLD_METERS
}

/**
 * Whose memory of announced warnings [subject] shares. A walk has one for its trail and the hiker, so
 * a warning that stands over both interrupts once, whatever the hiker looks at in between.
 */
internal fun WeatherAlertSession.watchKeyFor(subject: WeatherSubject): String =
    if (this is WeatherAlertSession.Walking) "walk:${hikeId.value}" else subject.key
