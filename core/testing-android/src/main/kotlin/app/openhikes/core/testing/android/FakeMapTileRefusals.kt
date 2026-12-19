package app.openhikes.core.testing.android

import app.openhikes.core.map.MapRefusalTelling
import app.openhikes.core.map.MapTileRefusals
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow

/**
 * Deterministic [MapTileRefusals] fake: what the map hears of its servers, set by a test. [refuse]
 * stands for a map whose server has refused its tiles long enough to be told of, [serve] for its
 * tiles coming through. When that is told, withdrawn, and told again is [MapRefusalTelling]'s rule,
 * the one the app's watch keeps: a map is told of once each time the hiker puts it on screen, a
 * lost connection withdraws the notice without starting a new showing, and only the map on screen
 * is told of.
 */
@Singleton
class FakeMapTileRefusals @Inject constructor() : MapTileRefusals {
    private val telling = MapRefusalTelling()
    private val refusing = mutableSetOf<String>()

    override val refusedStyleIds: StateFlow<Set<String>> = telling.refusedStyleIds

    @Synchronized
    override fun onMapShown(styleId: String, requestsAllowed: Boolean) {
        telling.show(styleId, requestsAllowed)
        if (styleId in refusing) telling.tell(styleId)
    }

    /** [styleId]'s server refuses it: told of now if it is on screen, else once it is. */
    @Synchronized
    fun refuse(styleId: String) {
        refusing += styleId
        telling.tell(styleId)
    }

    @Synchronized
    fun serve(styleId: String) {
        refusing -= styleId
        telling.withdraw(styleId)
    }
}
