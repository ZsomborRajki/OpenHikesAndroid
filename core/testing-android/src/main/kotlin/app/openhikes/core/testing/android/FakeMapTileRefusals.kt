package app.openhikes.core.testing.android

import app.openhikes.core.map.MapTileRefusals
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Deterministic [MapTileRefusals] fake: what the map hears of its servers, set by a test. [refuse]
 * stands for a map whose server goes on refusing its tiles, [serve] for its tiles coming through.
 */
@Singleton
class FakeMapTileRefusals @Inject constructor() : MapTileRefusals {
    override val refusedStyleIds = MutableStateFlow<Set<String>>(emptySet())

    fun refuse(styleId: String) {
        refusedStyleIds.update { it + styleId }
    }

    fun serve(styleId: String) {
        refusedStyleIds.update { it - styleId }
    }
}
