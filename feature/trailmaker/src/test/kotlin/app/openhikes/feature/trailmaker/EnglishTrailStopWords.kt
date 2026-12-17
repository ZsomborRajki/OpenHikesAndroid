package app.openhikes.feature.trailmaker

import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailStopRole

/** The English words of `values/strings.xml`, for view model tests that run without resources. */
internal object EnglishTrailStopWords : TrailStopWords {
    override fun role(role: TrailStopRole): String = when (role) {
        TrailStopRole.Start -> "Start"
        TrailStopRole.End -> "Destination"
        is TrailStopRole.Stop -> "Stop ${role.number}"
    }

    override fun pointAt(elevation: String): String = "Point at $elevation"

    override fun alongRoute(distance: String): String = "$distance along the route"

    override fun alternativeRoute(spokenTime: String): String = "Alternative route, $spokenTime"

    override fun placeKind(symbol: TrailPlaceSymbol?): String = symbol?.rawValue ?: "Place"
}
