package app.openhikes.core.map

import app.openhikes.core.model.MapStyleId
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlin.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Test
import org.maplibre.compose.resource.MapResourceKind

@OptIn(ExperimentalCoroutinesApi::class)
class MapTileRefusalWatchTest {
    private val clock = TestClock()
    private val scope = TestScope()
    private val watch = MapTileRefusalWatch(clock, scope)

    @Test
    fun aMapRefusedOutrightIsToldOnceItsTilesHaveBeenRefusedEnoughTimesAndItHeld() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL - 1) { watch.onAnswer(tile(OSM, it), FORBIDDEN) }
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)
        // A stray refusal or three is not yet a refused map.
        assertThat(watch.refusedStyleIds.value).isEmpty()

        watch.onAnswer(tile(OSM, 9), UNAUTHORIZED)
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS - 1)
        // Enough of them, but not yet held: the rest of the screen's answers may still serve a tile.
        assertThat(watch.refusedStyleIds.value).isEmpty()

        pass(1)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun aTileServedInBetweenStartsTheCountOver() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL - 1) { watch.onAnswer(tile(OSM, it), FORBIDDEN) }
        watch.onAnswer(tile(OSM, 10), OK)
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL - 1) { watch.onAnswer(tile(OSM, it), FORBIDDEN) }
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun anyAnswerThatServesATileEndsTheRefusal() {
        for (served in listOf(OK, NO_CONTENT, NOT_MODIFIED, NOT_FOUND)) {
            val watch = MapTileRefusalWatch(clock, scope)
            watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
            repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(tile(OSM, it), FORBIDDEN) }
            pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)
            assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)

            watch.onAnswer(tile(OSM, 99), served)

            assertThat(watch.refusedStyleIds.value).isEmpty()
        }
    }

    @Test
    fun aMissingTileEndsARunOfRefusalsBeforeItIsTold() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(tile(OSM, it), FORBIDDEN) }

        // A tile outside the map's coverage: no tile drawn, but the server answered this client.
        watch.onAnswer(tile(OSM, 50), NOT_FOUND)
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun aMapIsToldOfOnceWhileItStaysOnScreenEvenIfItsTilesAreRefusedAgain() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        refuseOutright(OSM)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
        pass(READ_MILLIS)
        watch.onAnswer(tile(OSM, 50), OK)

        // Some tiles let through, then refused again: the notice does not come and go.
        refuseOutright(OSM)
        refuseOutright(OSM)

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun aLostConnectionWithdrawsTheNoticeAndItsReturnIsNoNewShowing() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        refuseOutright(OSM)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)

        // No signal: nothing is asked, so nothing is refused, and the map draws what it holds.
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = false)
        assertThat(watch.refusedStyleIds.value).isEmpty()

        // Back, and refused again: the hiker was told already, and is not told at every return.
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        refuseOutright(OSM)
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = false)
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        refuseOutright(OSM)

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun refusalsHeardBeforeTheConnectionWentDoNotJoinThoseAfter() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL - 1) { watch.onAnswer(tile(OSM, it), FORBIDDEN) }
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = false)
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)

        watch.onAnswer(tile(OSM, 9), FORBIDDEN)
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun aRunHeardWhileTheConnectionWasStillHeldBackIsToldOnceItCountsAsBack() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = false)
        // The map asks again the moment the connection is back, before the map counts it as back.
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(tile(OSM, it), FORBIDDEN) }
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)
        assertThat(watch.refusedStyleIds.value).isEmpty()

        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)

        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun onlyTheMapOnScreenIsToldOf() {
        watch.onMapShown(MapStyleId.OPENHIKES, requestsAllowed = true)
        refuseOutright(OSM)
        assertThat(watch.refusedStyleIds.value).isEmpty()

        // Its first answers can come in before the map is said to be on screen: they still tell.
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)

        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun refusalsFarApartAreNoRunAndTellNothing() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        watch.onAnswer(tile(OSM, 1), OK)
        repeat(3) { watch.onAnswer(tile(OSM, it), TOO_MANY_REQUESTS) }

        // An hour later, a single limit: not the same refusal as the three before.
        pass(Duration.ofHours(1).toMillis())
        watch.onAnswer(tile(OSM, 9), TOO_MANY_REQUESTS)
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun aRunEndedByATileWithinTheHoldIsNeverToldAndSpendsNothing() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        watch.onAnswer(tile(OSM, 1), OK)
        repeat(3) { watch.onAnswer(tile(OSM, it), TOO_MANY_REQUESTS) }
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)
        watch.onAnswer(tile(OSM, 9), TOO_MANY_REQUESTS)

        // The next tile comes through at once: no notice flashes up.
        pass(100)
        watch.onAnswer(tile(OSM, 10), OK)
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)
        assertThat(watch.refusedStyleIds.value).isEmpty()

        // So a real refusal later in the same showing is still told.
        repeat(20) { watch.onAnswer(tile(OSM, it), FORBIDDEN) }
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun aSlowAnswerToARequestSentBeforeTheRefusalsNeitherEndsNorWithdrawsThem() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        val early = watch.onSent()
        val refusedRequests = List(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onSent() }

        // Four requests sent after it are refused first; its own 200 comes in last.
        refusedRequests.forEachIndexed { index, sent -> watch.onAnswer(tile(OSM, index), FORBIDDEN, sent) }
        watch.onAnswer(tile(OSM, 50), OK, early)
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)

        watch.onAnswer(tile(OSM, 51), OK, early)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun aTileSentAfterTheRefusalsBeganEndsThemHoweverLateItsAnswerCame() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        val firstRefused = watch.onSent()
        val later = watch.onSent()
        val laterRefused = List(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onSent() }

        watch.onAnswer(tile(OSM, 0), FORBIDDEN, firstRefused)
        laterRefused.forEachIndexed { index, sent -> watch.onAnswer(tile(OSM, index + 1), FORBIDDEN, sent) }
        watch.onAnswer(tile(OSM, 50), OK, later)
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun aRefusalOfARequestSentBeforeATileWasServedCountsForNothing() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        val older = List(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onSent() }
        watch.onAnswer(tile(OSM, 50), OK)

        older.forEachIndexed { index, sent -> watch.onAnswer(tile(OSM, index), FORBIDDEN, sent) }
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun aBurstOfRateLimitsWhilePanningAMapThatDrewSaysNothing() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        watch.onAnswer(tile(OSM, 99), OK)
        repeat(40) {
            watch.onAnswer(tile(OSM, it), TOO_MANY_REQUESTS)
            pass(500)
        }

        // Twenty seconds of them, then the hiker stops: the map may load the moment they move it.
        pass(Duration.ofHours(1).toMillis())
        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun rateLimitsStillComingAfterTheHoldMakeTheMapRefused() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        watch.onAnswer(tile(OSM, 99), OK)
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(tile(OSM, it), TOO_MANY_REQUESTS) }
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS - 1)
        watch.onAnswer(tile(OSM, 20), TOO_MANY_REQUESTS)
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)
        assertThat(watch.refusedStyleIds.value).isEmpty()

        pass(1)
        watch.onAnswer(tile(OSM, 21), TOO_MANY_REQUESTS)
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)

        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun aMapWhoseWholeFirstScreenIsLimitedIsToldThoughTheHikerDoesNotMoveIt() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        // An account over its quota: every tile of the first screen limited, none asked again.
        repeat(12) { watch.onAnswer(tile(OSM, it), TOO_MANY_REQUESTS) }
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS - 1)
        assertThat(watch.refusedStyleIds.value).isEmpty()

        pass(1)

        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun aLimitedFirstScreenThatLetsATileThroughIsNotTold() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        repeat(12) { watch.onAnswer(tile(OSM, it), TOO_MANY_REQUESTS) }
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS / 2)
        watch.onAnswer(tile(OSM, 50), OK)
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)
        assertThat(watch.refusedStyleIds.value).isEmpty()

        // Nor one switched away from before the limit had held.
        repeat(12) { watch.onAnswer(tile(OSM, it), TOO_MANY_REQUESTS) }
        watch.onMapShown(MapStyleId.OPENFREEMAP, requestsAllowed = true)
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)
        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun aRateLimitThatLetATileThroughHasToGoOnAgainFromThere() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(tile(OSM, it), TOO_MANY_REQUESTS) }
        pass(20_000)
        watch.onAnswer(tile(OSM, 10), OK)
        pass(20_000)
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(tile(OSM, it), TOO_MANY_REQUESTS) }
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun serverErrorsAndOtherAnswersSayNothingEitherWay() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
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
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        val drawn = { index: Int ->
            MapHttpRequest(tileUrl(OSM, index), priorEtag = "\"v1\"", priorExpires = Instant.fromEpochSeconds(0))
        }
        repeat(10) { watch.onAnswer(drawn(it), FORBIDDEN) }
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)
        assertThat(watch.refusedStyleIds.value).isEmpty()

        // A copy MapLibre handed back because it could not draw it is no drawn copy: that counts.
        val undrawable = { index: Int ->
            MapHttpRequest(tileUrl(OSM, index), priorEtag = "\"v1\"", priorData = ByteArray(4))
        }
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(undrawable(it), FORBIDDEN) }
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun aRefusedStyleOrTileJsonIsEnoughButARefusedSpriteOrFontNever() {
        watch.onMapShown(MapStyleId.OPENFREEMAP, requestsAllowed = true)
        for (kind in listOf(MapResourceKind.SpriteJson, MapResourceKind.SpriteImage, MapResourceKind.Glyphs)) {
            repeat(10) { watch.onAnswer(MapHttpRequest(OPENFREEMAP_SPRITE, kind = kind), FORBIDDEN) }
        }
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)
        assertThat(watch.refusedStyleIds.value).isEmpty()

        watch.onAnswer(MapHttpRequest(OPENFREEMAP_STYLE, kind = MapResourceKind.Style), FORBIDDEN)
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OPENFREEMAP)

        val another = MapTileRefusalWatch(clock, scope)
        another.onMapShown(MapStyleId.OPENFREEMAP, requestsAllowed = true)
        another.onAnswer(MapHttpRequest(OPENFREEMAP_TILE_JSON, kind = MapResourceKind.Source), UNAUTHORIZED)
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)
        assertThat(another.refusedStyleIds.value).containsExactly(MapStyleId.OPENFREEMAP)
    }

    @Test
    fun onlyATileComingThroughShowsTheMapDrawing() {
        watch.onMapShown(MapStyleId.OPENFREEMAP, requestsAllowed = true)
        refuseOutright(OPENFREEMAP_TILE_PREFIX)

        // Its style coming through again, while its tiles are still refused, changes nothing.
        watch.onAnswer(MapHttpRequest(OPENFREEMAP_STYLE, kind = MapResourceKind.Style), OK)

        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OPENFREEMAP)
    }

    @Test
    fun eachMapIsJudgedByItsOwnTilesOnly() {
        watch.onMapShown(MapStyleId.STADIA_OUTDOORS, requestsAllowed = true)
        refuseOutright(STADIA_OUTDOORS)

        // Stamen Terrain shares Stadia's server and key, but its tiles have not been refused.
        watch.onAnswer(tile(STAMEN_TERRAIN, 1), OK)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.STADIA_OUTDOORS)

        // Another map's refusals do not tell while it is not on screen, nor serve the one that is.
        refuseOutright(THUNDERFOREST)
        watch.onAnswer(tile(THUNDERFOREST, 7), OK)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.STADIA_OUTDOORS)

        watch.onMapShown(MapStyleId.STAMEN_TERRAIN, requestsAllowed = true)
        refuseOutright(STAMEN_TERRAIN)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.STAMEN_TERRAIN)
    }

    @Test
    fun answersFromServersOfNoCatalogMapAreNotHeard() {
        watch.onMapShown(MapStyleId.OPENHIKES, requestsAllowed = true)
        repeat(10) { watch.onAnswer(MapHttpRequest("https://tiles.example.org/1/2/$it.png"), FORBIDDEN) }
        repeat(10) { watch.onAnswer(MapHttpRequest("https://tiles.openhikes.app/basemap/1/2/$it.mvt"), FORBIDDEN) }
        pass(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun aMapPutOnScreenAgainIsJudgedAfreshAndCanBeToldOfAgain() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        refuseOutright(OSM)
        pass(READ_MILLIS)
        watch.onAnswer(tile(OSM, 50), OK)

        // The hiker switched to another map and back.
        watch.onMapShown(MapStyleId.OPENFREEMAP, requestsAllowed = true)
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        watch.onAnswer(tile(OSM, 1), FORBIDDEN)
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)
        // Its old refusals are gone with the old showing: it takes a new run to tell again.
        assertThat(watch.refusedStyleIds.value).isEmpty()

        refuseOutright(OSM)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun switchingToAnotherMapEndsTheRefusalOfTheOneBefore() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        refuseOutright(OSM)

        watch.onMapShown(MapStyleId.OPENHIKES, requestsAllowed = true)

        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun theSameMapShownAgainIsNotPutOnScreenAgain() {
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        refuseOutright(OSM)

        // Said again (the screen rotated, the session changed): still refused, and still told once.
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)

        watch.onAnswer(tile(OSM, 50), OK)
        watch.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        refuseOutright(OSM)
        assertThat(watch.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun theStateNamesMapsOnlyNeverTheKeyItsRequestsCarried() {
        watch.onMapShown(MapStyleId.THUNDERFOREST_OUTDOORS, requestsAllowed = true)
        refuseOutright(STADIA_OUTDOORS)
        refuseOutright(THUNDERFOREST)

        assertThat(watch.refusedStyleIds.value).containsExactly(MapStyleId.THUNDERFOREST_OUTDOORS)
        assertThat(watch.refusedStyleIds.value.joinToString()).doesNotContain(KEY)
    }

    /** Refuses a screen of [prefix]'s tiles outright and lets the refusal hold. */
    private fun refuseOutright(prefix: String) {
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { watch.onAnswer(tile(prefix, it), FORBIDDEN) }
        pass(MapTileRefusalWatch.TELL_HOLD_MILLIS)
    }

    /** Time passes, on the clock the watch reads and the one its check waits on alike. */
    private fun pass(millis: Long) {
        clock.advanceBy(Duration.ofMillis(millis))
        scope.advanceTimeBy(millis)
        scope.runCurrent()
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

        /** Long enough for a hiker to have read the notice. */
        const val READ_MILLIS = 10_000L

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
