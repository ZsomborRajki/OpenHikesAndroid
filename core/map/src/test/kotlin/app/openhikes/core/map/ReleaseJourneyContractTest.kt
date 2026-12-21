package app.openhikes.core.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtGeometryCodec
import app.openhikes.core.common.weather.OpenMeteoResponseDecoder
import app.openhikes.core.location.RecordingNotificationBuilder
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.RouteShade
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.VectorTileArchiveManifest
import app.openhikes.core.network.HttpOpenMeteoWeatherDataSource
import app.openhikes.core.network.VectorTileArchivesManager
import app.openhikes.core.ui.format.WeatherReadingFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.releasetest.AppMapLook
import app.openhikes.releasetest.AppRecordingNotification
import app.openhikes.releasetest.AppTestTags
import app.openhikes.releasetest.EarthTile
import app.openhikes.releasetest.ServedAnswer
import app.openhikes.releasetest.ServedForecast
import app.openhikes.releasetest.ServedHosts
import app.openhikes.releasetest.ServedManifest
import app.openhikes.releasetest.ServedPlan
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.lang.reflect.Modifier
import java.net.URI
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.Json
import org.junit.Test

/**
 * The minified release journey (`:releasetest`) carries copies of the app's test tags and map
 * look, and of the hosts and payloads its closed network serves, since none of the app's classes
 * may be on its classpath. A copy that drifts from the app would fail only on the device, as a
 * timeout; this fails at unit-test time instead, and checks each payload decodes, with the app's
 * own decoder, to what the journey looks for on screen.
 */
class ReleaseJourneyContractTest {
    @Test
    fun everyTagTheJourneyUsesEqualsTheAppsTagOfTheSameName() {
        val copies = AppTestTags::class.java.declaredFields.filter { field ->
            Modifier.isStatic(field.modifiers) && field.type == String::class.java
        }
        assertThat(copies).isNotEmpty()
        for (copy in copies) {
            val appTag = runCatching { OpenHikesTestTags::class.java.getField(copy.name).get(null) }.getOrNull()
            assertWithMessage("OpenHikesTestTags.${copy.name}").that(appTag).isEqualTo(copy.get(null))
        }
    }

    @Test
    fun theJourneysRecordingNotificationMatchesTheAppsBuilder() {
        assertThat(AppRecordingNotification.CHANNEL_ID).isEqualTo(RecordingNotificationBuilder.CHANNEL_ID)
        assertThat(AppRecordingNotification.NOTIFICATION_ID).isEqualTo(RecordingNotificationBuilder.NOTIFICATION_ID)
    }

    @Test
    fun theJourneysMapBackgroundIsTheDefaultStylesBackground() {
        val paletteId = checkNotNull(MapStyleCatalog.default.vectorPalette) { "The default style has no palette" }
        val background = openHikesVectorPaletteFor(paletteId).empty.toArgb() and RGB

        assertThat(AppMapLook.DEFAULT_STYLE_BACKGROUND_RGB).isEqualTo(background)
    }

    @Test
    fun theJourneysHikeLineColorsAreTheAppsRouteTints() {
        val tints = RouteTint.palette.map { hex -> hex.removePrefix("#").toInt(radix = 16) }

        assertThat(AppMapLook.HIKE_LINE_PALETTE_RGB).containsExactlyElementsIn(tints).inOrder()
        assertThat(tints.all(AppMapLook::isHikeLineColor)).isTrue()
    }

    @Test
    fun theJourneyRecognizesTheAppsElevationShadesForTheMockWalk() {
        val shades = RouteShade.scale.take(RouteShade.HARD.step + 1)
            .map { shade -> shade.hexColor.removePrefix("#").toInt(radix = 16) }

        assertThat(AppMapLook.ELEVATION_SHADE_PALETTE_RGB).containsExactlyElementsIn(shades).inOrder()
        assertThat(shades.all(AppMapLook::isHikeLineColor)).isTrue()
    }

    @Test
    fun theJourneyDoesNotCountBackgroundLandCasingOrHikerDotAsHikeLine() {
        val paletteId = checkNotNull(MapStyleCatalog.default.vectorPalette) { "The default style has no palette" }
        val palette = openHikesVectorPaletteFor(paletteId)
        val foregrounds = listOf(MapLineOutline.OverLightMap.color, HikerDotColor)

        for (background in listOf(palette.empty, palette.water, palette.earth)) {
            for (foreground in foregrounds) {
                for (coverage in 0..MAX_CHANNEL) {
                    val antialiased = foreground.copy(alpha = coverage.toFloat() / MAX_CHANNEL)
                    assertNotHikeLine(antialiased.compositeOver(background))
                }
            }
        }
    }

    @Test
    fun theJourneysLandIsTheDefaultStylesEarth() {
        val paletteId = checkNotNull(MapStyleCatalog.default.vectorPalette) { "The default style has no palette" }
        val earth = openHikesVectorPaletteFor(paletteId).earth.toArgb() and RGB

        assertThat(AppMapLook.DEFAULT_STYLE_LAND_RGB).isEqualTo(earth)
        assertThat(AppMapLook.DEFAULT_STYLE_LAND_RGB).isNotEqualTo(AppMapLook.DEFAULT_STYLE_BACKGROUND_RGB)
    }

    @Test
    fun theServedHostsAreTheAppsOwn() {
        assertThat(URI(VectorTileArchiveManifest.DEFAULT_SERVER_BASE_URL).host).isEqualTo(ServedHosts.TILES)
        val forecast = URI(HttpOpenMeteoWeatherDataSource.DEFAULT_ENDPOINT)
        assertThat(forecast.host).isEqualTo(ServedHosts.FORECAST)
        assertThat(forecast.path).isEqualTo(ServedForecast.PATH)
    }

    @Test
    fun theServedManifestDecodesToTheServedArchiveAndOutranksTheBundledOne() {
        val served = MANIFEST_JSON.decodeFromString(VectorTileArchiveManifest.serializer(), ServedManifest.JSON)
        val source = checkNotNull(served.sourceOn(VectorTileArchiveManifest.DEFAULT_SERVER_BASE_URL)) {
            "The app would draw no basemap from the served manifest"
        }

        assertThat(served.version).isEqualTo(VectorTileArchiveManifest.CURRENT_VERSION)
        assertThat(source.basemapArchiveName).isEqualTo(ServedManifest.BASEMAP_ARCHIVE)
        assertThat(source.basemapUrl).isEqualTo("https://${ServedHosts.TILES}/${ServedManifest.BASEMAP_ARCHIVE}")
        assertThat(served.revision).isGreaterThan(bundledManifest().revision)
    }

    @Test
    fun theServedTileIsOneEarthPolygonCoveringTheWholeTile() {
        val tile = MapboxVectorTile.decode(EarthTile.BYTES)
        val earth = checkNotNull(tile.layers[EarthTile.LAYER]) { "The served tile has no earth layer" }
        val polygons = MvtGeometryCodec.decodePolygons(earth.features.single().geometry)
        val ring = polygons.single().outer

        assertThat(tile.layers.keys).containsExactly(EarthTile.LAYER)
        assertThat(earth.extent).isEqualTo(MapboxVectorTile.DEFAULT_EXTENT)
        assertThat(ring.minOf { it.x }).isLessThan(0)
        assertThat(ring.minOf { it.y }).isLessThan(0)
        assertThat(ring.maxOf { it.x }).isGreaterThan(EarthTile.EXTENT)
        assertThat(ring.maxOf { it.y }).isGreaterThan(EarthTile.EXTENT)
    }

    @Test
    fun theServedForecastDecodesToTheTemperatureTheBadgeReads() {
        val now = 1_797_000_000L
        val snapshot = OpenMeteoResponseDecoder.decode(ServedForecast.json(now))
        // What formatTemperatureNarrow shows on the journey's English device: the rounded figure and
        // a degree sign. Its locale's number format needs Android's ICU, which this JVM test lacks.
        val readings = DistanceUnit.entries.map { unit ->
            "${WeatherReadingFormatter.roundedTemperatureDegrees(snapshot.temperatureCelsius, unit)}°"
        }

        assertThat(snapshot.capturedAtEpochMillis).isEqualTo(now * MILLIS_PER_SECOND)
        assertThat(readings).containsExactlyElementsIn(ServedForecast.BADGE_READINGS)
    }

    @Test
    fun thePlanServesEachPlannedRequestAndRefusesTheRest() {
        val now = 1_797_000_000L
        val tilePath = "/${ServedManifest.BASEMAP_ARCHIVE}/14/8712/5741.mvt"
        val bundledTilePath = "/${bundledManifest().basemaps.first().name}/14/8712/5741.mvt"
        val forecastQuery = "${ServedForecast.PATH}?latitude=47.7&longitude=12.8&current=temperature_2m"

        fun get(host: String, target: String) = ServedPlan.answer("GET", host, target, now, acceptsGzip = true)

        assertThat(get(ServedHosts.TILES, ServedManifest.PATH).label).isEqualTo(ServedPlan.MANIFEST)
        assertThat(get(ServedHosts.TILES, tilePath).label).isEqualTo(ServedPlan.TILE)
        assertThat(get(ServedHosts.FORECAST, forecastQuery).label).isEqualTo(ServedPlan.FORECAST)
        assertThat(get(ServedHosts.TILES, bundledTilePath).isPlanned).isFalse()
        assertThat(get(ServedHosts.FORECAST, ServedManifest.PATH).isPlanned).isFalse()
        assertThat(ServedPlan.answer("POST", ServedHosts.TILES, ServedManifest.PATH, now, acceptsGzip = true).isPlanned)
            .isFalse()
        assertThat(ServedPlan.servesHost("tile.openstreetmap.org")).isFalse()
    }

    @Test
    fun theForecastIsServedGzipEncodedAndInflatesToTheForecastTheAppDecodes() {
        val now = 1_797_000_000L
        val forecastQuery = "${ServedForecast.PATH}?latitude=47.7&longitude=12.8&current=temperature_2m"

        val served = ServedPlan.answer("GET", ServedHosts.FORECAST, forecastQuery, now, acceptsGzip = true)
        val inflated = GZIPInputStream(served.body.inputStream()).use { it.readBytes() }.decodeToString()
        val withoutGzip = ServedPlan.answer("GET", ServedHosts.FORECAST, forecastQuery, now, acceptsGzip = false)

        assertThat(served.contentEncoding).isEqualTo("gzip")
        assertThat(inflated).isEqualTo(ServedForecast.json(now))
        assertThat(
            OpenMeteoResponseDecoder.decode(inflated).temperatureCelsius
        ).isEqualTo(ServedForecast.TEMPERATURE_CELSIUS)
        assertThat(withoutGzip.isPlanned).isFalse()
        assertThat(withoutGzip.status).isEqualTo(ServedAnswer.HTTP_NOT_ACCEPTABLE)
    }

    @Test
    fun okHttpsAcceptEncodingAcceptsGzip() {
        assertThat(ServedPlan.acceptsGzip("gzip")).isTrue()
        assertThat(ServedPlan.acceptsGzip("br, GZIP;q=0.8")).isTrue()
        assertThat(ServedPlan.acceptsGzip("identity")).isFalse()
        assertThat(ServedPlan.acceptsGzip(null)).isFalse()
    }

    private fun assertNotHikeLine(color: Color) {
        val argb = color.toArgb()
        assertWithMessage("Map pixel 0x${(argb and RGB).toString(16)} should not count as a hike line")
            .that(AppMapLook.isHikeLineColor(argb)).isFalse()
    }

    private fun bundledManifest(): VectorTileArchiveManifest {
        val bundled = checkNotNull(VectorTileArchivesManager::class.java.getResourceAsStream(BUNDLED_MANIFEST)) {
            "No bundled manifest at $BUNDLED_MANIFEST"
        }
        return MANIFEST_JSON.decodeFromString(
            VectorTileArchiveManifest.serializer(),
            bundled.use { it.readBytes().decodeToString() }
        )
    }

    private companion object {
        const val RGB = 0xFFFFFF
        const val MAX_CHANNEL = 255
        const val MILLIS_PER_SECOND = 1_000L
        const val BUNDLED_MANIFEST = "/manifests/VectorTileArchiveManifest.json"
        val MANIFEST_JSON = Json { ignoreUnknownKeys = true }
    }
}
