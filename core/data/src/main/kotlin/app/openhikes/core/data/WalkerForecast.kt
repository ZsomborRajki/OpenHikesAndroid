package app.openhikes.core.data

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlertSession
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
     * Whether the warnings of [subject] may interrupt during [session]: those of the walk's own
     * subjects, and of any other forecast that is about where the hiker is.
     */
    fun mayInterrupt(subject: WeatherSubject, session: WeatherAlertSession): Boolean = session.covers(subject) ||
        (session is WeatherAlertSession.Walking && position?.let { subject.isAround(it) } == true)

    private fun WeatherSubject.isAround(hiker: GeoCoordinate): Boolean =
        RouteGeometry.distanceMeters(coordinate, hiker) < WeatherFocus.MOVEMENT_THRESHOLD_METERS
}
