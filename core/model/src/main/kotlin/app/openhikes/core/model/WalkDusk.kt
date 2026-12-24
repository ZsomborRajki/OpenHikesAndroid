package app.openhikes.core.model

/**
 * Which dusk a walk under way is measured against ([DuskWatch]).
 *
 * A forecast's is taken wherever there is one for the day: it is what the forecast sheet shows, and
 * the warning should not name another time. Without one the phone works dusk out itself ([SolarDay]),
 * so that nothing has to be asked for a walk that started with the app closed, whose position stays on
 * the phone, or for one with no signal. In the middle latitudes the two are within a minute of each
 * other. A warning is given once per walk, whichever it came from, so a forecast that arrives during
 * the walk neither repeats nor corrects it.
 *
 * Either way it is the dusk of the sun's own day at the trail that the hiker is in: before the sun's
 * midnight the one of this evening, over or not, and from then on that of the coming evening. A
 * forecast fetched on another day names another day's dusk, and is passed over for it.
 */
object WalkDusk {
    fun epochMillis(coordinate: GeoCoordinate?, forecastDuskEpochMillis: Long?, atEpochMillis: Long): Long? {
        if (coordinate == null) return forecastDuskEpochMillis
        val today = SolarDay.containing(atEpochMillis, coordinate)
        return forecastDuskEpochMillis?.takeIf { it in today } ?: today.civilDuskEpochMillis
    }
}
