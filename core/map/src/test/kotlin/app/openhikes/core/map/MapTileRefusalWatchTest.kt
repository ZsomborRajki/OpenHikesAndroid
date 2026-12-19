package app.openhikes.core.map

import app.openhikes.core.model.MapStyleId
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlin.time.Instant
import org.junit.Test
import org.maplibre.compose.resource.MapResourceKind

class MapTileRefusalWatchTest {
    private val clock = TestClock()
    private val watch = MapTileRefusalWatch(clock)

    @Test
    fun aMapRefusedOutrightIsRefusedOnceItsTilesHaveBeenRefusedEnoughTimes() {
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL - 1) { watch.onAnswer(tile(OSM, it), FORBIDDEN) }
        // A stray refusal or three, with nothing served yet, is not yet a refused map.
        assertThat(watch.refusedStyleIds.value).isEmpty()

        watch.onAnswer(tile(OSM, 9), UNAUTHORIZED)

        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun aTileServedInBetweenStartsTheCountOver() {
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL - 1) { watch.onAnswer(tile(OSM, it), FORBIDDEN) }
        watch.onAnswer(tile(OSM, 10), OK)
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL - 1) { watch.onAnswer(tile(OSM, it), FORBIDDEN) }

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun anyAnswerThatServesATileEndsTheRefusal() {
        for (served in listOf(OK, NO_CONTENT, NOT_MODIFIED, NOT_FOUND)) {
            val watch = MapTileRefusalWatch(clock)
            repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(tile(OSM, it), FORBIDDEN) }
            assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)

            watch.onAnswer(tile(OSM, 99), served)

            assertThat(watch.refusedStyleIds.value).isEmpty()
        }
    }

    @Test
    fun aMapIsToldOfOnceWhileItStaysOnScreenEvenIfItsTilesAreRefusedAgain() {
        watch.onMapShown(MapStyleId.OSM_RASTER)
        refuseOutright(OSM)
        watch.onAnswer(tile(OSM, 50), OK)

        // Some tiles let through, then refused again: the notice does not come and go.
        refuseOutright(OSM)
        refuseOutright(OSM)

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun aBurstOfRateLimitsWhilePanningSaysNothing() {
        repeat(40) {
            watch.onAnswer(tile(OSM, it), TOO_MANY_REQUESTS)
            clock.advanceBy(Duration.ofMillis(500))
        }

        // Twenty seconds of them, and the map may load the moment the hiker stops.
        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun rateLimitsStillComingAfterTheHoldMakeTheMapRefused() {
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(tile(OSM, it), TOO_MANY_REQUESTS) }
        clock.advanceBy(Duration.ofMillis(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS - 1))
        watch.onAnswer(tile(OSM, 20), TOO_MANY_REQUESTS)
        assertThat(watch.refusedStyleIds.value).isEmpty()

        clock.advanceBy(Duration.ofMillis(1))
        watch.onAnswer(tile(OSM, 21), TOO_MANY_REQUESTS)

        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun aRateLimitThatLetATileThroughHasToGoOnAgainFromThere() {
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(tile(OSM, it), TOO_MANY_REQUESTS) }
        clock.advanceBy(Duration.ofSeconds(20))
        watch.onAnswer(tile(OSM, 10), OK)
        clock.advanceBy(Duration.ofSeconds(20))
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(tile(OSM, it), TOO_MANY_REQUESTS) }

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun serverErrorsAndOtherAnswersSayNothingEitherWay() {
        refuseOutright(OSM)
        for (status in listOf(500, 502, 503, 504, 400, 410)) {
            repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(tile(THUNDERFOREST, it), status) }
            watch.onAnswer(tile(OSM, 50), status)
        }

        // Neither marked refused, nor cleared: only a refusal or a served tile speaks.
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun aRefusedRevalidationOfACopyAlreadyDrawnSaysNothing() {
        val drawn = { index: Int ->
            MapHttpRequest(tileUrl(OSM, index), priorEtag = "\"v1\"", priorExpires = Instant.fromEpochSeconds(0))
        }
        repeat(10) { watch.onAnswer(drawn(it), FORBIDDEN) }
        assertThat(watch.refusedStyleIds.value).isEmpty()

        // A copy MapLibre handed back because it could not draw it is no drawn copy: that counts.
        val undrawable = { index: Int ->
            MapHttpRequest(tileUrl(OSM, index), priorEtag = "\"v1\"", priorData = ByteArray(4))
        }
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(undrawable(it), FORBIDDEN) }
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun aRefusedStyleOrTileJsonIsEnoughButARefusedSpriteOrFontNever() {
        for (kind in listOf(MapResourceKind.SpriteJson, MapResourceKind.SpriteImage, MapResourceKind.Glyphs)) {
            repeat(10) { watch.onAnswer(MapHttpRequest(OPENFREEMAP_SPRITE, kind = kind), FORBIDDEN) }
        }
        assertThat(watch.refusedStyleIds.value).isEmpty()

        watch.onAnswer(MapHttpRequest(OPENFREEMAP_STYLE, kind = MapResourceKind.Style), FORBIDDEN)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OPENFREEMAP)

        val another = MapTileRefusalWatch(clock)
        another.onAnswer(MapHttpRequest(OPENFREEMAP_TILE_JSON, kind = MapResourceKind.Source), UNAUTHORIZED)
        assertThat(another.refusedStyleIds.value).containsExactly(MapStyleId.OPENFREEMAP)
    }

    @Test
    fun onlyATileComingThroughShowsTheMapDrawing() {
        refuseOutright(OPENFREEMAP_TILE_PREFIX)

        // Its style coming through again, while its tiles are still refused, changes nothing.
        watch.onAnswer(MapHttpRequest(OPENFREEMAP_STYLE, kind = MapResourceKind.Style), OK)

        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OPENFREEMAP)
    }

    @Test
    fun eachMapIsJudgedByItsOwnTilesOnly() {
        refuseOutright(STADIA_OUTDOORS)

        // Stamen Terrain shares Stadia's server and key, but its tiles have not been refused.
        watch.onAnswer(tile(STAMEN_TERRAIN, 1), OK)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.STADIA_OUTDOORS)

        refuseOutright(THUNDERFOREST)
        watch.onAnswer(tile(STADIA_OUTDOORS, 7), OK)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.THUNDERFOREST_OUTDOORS)

        refuseOutright(STAMEN_TERRAIN)
        assertThat(watch.refusedStyleIds.value)
            .containsExactly(MapStyleId.THUNDERFOREST_OUTDOORS, MapStyleId.STAMEN_TERRAIN)
    }

    @Test
    fun answersFromServersOfNoCatalogMapAreNotHeard() {
        repeat(10) { watch.onAnswer(MapHttpRequest("https://tiles.example.org/1/2/$it.png"), FORBIDDEN) }
        repeat(10) { watch.onAnswer(MapHttpRequest("https://tiles.openhikes.app/basemap/1/2/$it.mvt"), FORBIDDEN) }

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun aMapPutOnScreenAgainIsJudgedAfreshAndCanBeToldOfAgain() {
        watch.onMapShown(MapStyleId.OSM_RASTER)
        refuseOutright(OSM)
        watch.onAnswer(tile(OSM, 50), OK)

        // The hiker switched to another map and back.
        watch.onMapShown(MapStyleId.OPENFREEMAP)
        watch.onMapShown(MapStyleId.OSM_RASTER)
        watch.onAnswer(tile(OSM, 1), FORBIDDEN)
        // Its old refusals are gone with the old showing: it takes a new run to tell again.
        assertThat(watch.refusedStyleIds.value).isEmpty()

        refuseOutright(OSM)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun switchingToAnotherMapEndsTheRefusalOfTheOneBefore() {
        watch.onMapShown(MapStyleId.OSM_RASTER)
        refuseOutright(OSM)

        watch.onMapShown(null)

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun theSameMapDrawnAgainIsNotPutOnScreenAgain() {
        watch.onMapShown(MapStyleId.OSM_RASTER)
        refuseOutright(OSM)

        // The screen rotated: the same map is drawn again, still refused, and still told once.
        watch.onMapShown(MapStyleId.OSM_RASTER)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)

        watch.onAnswer(tile(OSM, 50), OK)
        watch.onMapShown(MapStyleId.OSM_RASTER)
        refuseOutright(OSM)
        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun theStateNamesMapsOnlyNeverTheKeyItsRequestsCarried() {
        refuseOutright(STADIA_OUTDOORS)
        refuseOutright(THUNDERFOREST)

        assertThat(watch.refusedStyleIds.value)
            .containsExactly(MapStyleId.STADIA_OUTDOORS, MapStyleId.THUNDERFOREST_OUTDOORS)
        assertThat(watch.refusedStyleIds.value.joinToString()).doesNotContain(KEY)
    }

    private fun refuseOutright(prefix: String) {
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(tile(prefix, it), FORBIDDEN) }
    }

    private fun tile(prefix: String, index: Int): MapHttpRequest = MapHttpRequest(tileUrl(prefix, index))

    private fun tileUrl(prefix: String, index: Int): String = if (prefix.contains("{i}")) {
        prefix.replace("{i}", index.toString())
    } else {
        "$prefix$index"
    }

    private companion object {
        const val OK = 200
        const val NO_CONTENT = 204
        const val NOT_MODIFIED = 304
        const val UNAUTHORIZED = 401
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val TOO_MANY_REQUESTS = 429
        const val KEY = "demo-key"

        const val OSM = "https://tile.openstreetmap.org/15/17000/1100"
        const val STADIA_OUTDOORS = "https://tiles.stadiamaps.com/tiles/outdoors/15/17000/{i}.png?api_key=$KEY"
        const val STAMEN_TERRAIN = "https://tiles.stadiamaps.com/tiles/stamen_terrain/15/17000/{i}.png?api_key=$KEY"
        const val THUNDERFOREST = "https://tile.thunderforest.com/outdoors/15/17000/{i}.png?apikey=$KEY"
        const val OPENFREEMAP_TILE_PREFIX = "https://tiles.openfreemap.org/planet/20261214_190122_pt/14/8780/57"
        const val OPENFREEMAP_TILE = "https://tiles.openfreemap.org/planet/20261214_190122_pt/14/8780/5714.pbf"
        const val OPENFREEMAP_STYLE = "https://tiles.openfreemap.org/styles/liberty"
        const val OPENFREEMAP_TILE_JSON = "https://tiles.openfreemap.org/planet"
        const val OPENFREEMAP_SPRITE = "https://tiles.openfreemap.org/sprites/ofm_f384/ofm@2x.json"
    }
}
