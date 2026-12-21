package app.openhikes.core.map

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import javax.imageio.ImageIO
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.maplibre.compose.resource.MapResourceLoad

class OpenHikesPointSpritesTest {
    @Test
    fun eachRuleHasBothPalettesAndEachSymbolHasVisiblePixels() = runTest {
        val sprites = OpenHikesPointSprites(StandardTestDispatcher(testScheduler))
        suspend fun bytes(suffix: String): ByteArray =
            (sprites.loadUrl(OpenHikesPointSprites.URL + suffix) as MapResourceLoad.Bytes).bytes

        val index = Json.parseToJsonElement(bytes(".json").decodeToString()).jsonObject
        val sheet = ImageIO.read(bytes(".png").inputStream())
        assertThat(bytes("@2x.json")).isEqualTo(bytes(".json"))
        assertThat(bytes("@2x.png")).isEqualTo(bytes(".png"))
        assertThat(sprites.loadUrl("${OpenHikesPointSprites.URL}/../other.png"))
            .isInstanceOf(MapResourceLoad.NoContent::class.java)

        val entries = rules()
        val nativeKinds = OpenHikesPoiStyle.PRIMARY_KINDS + OpenHikesPoiStyle.SUMMIT_KINDS
        assertThat(entries.map { it.jsonObject.getValue("kind").jsonPrimitive.content }).containsNoneIn(nativeKinds)
        val symbols = entries.flatMap { rule ->
            listOf("normal", "restricted").flatMap { variant ->
                val point = rule.jsonObject[variant]?.jsonObject?.get("point")?.jsonObject
                listOf("icon", "smallIcon").mapNotNull { key -> point?.get(key)?.jsonPrimitive?.content }
            }
        }.toSet()
        assertThat(symbols).containsAtLeast("carto-amenity-bench", "carto-historic-castle", "carto-tourism-guidepost")
        val hiking = listOf(
            "water", "toilets", "shelter", "viewpoint", "camp", "hospital", "train", "lift", "peak", "saddle"
        ).map { "openhikes-$it" }
        assertThat(index.keys).containsExactlyElementsIn(symbols.flatMap { listOf(it, "dark-$it") } + hiking)
        for ((key, rect) in index) {
            fun coordinate(name: String) = rect.jsonObject.getValue(name).jsonPrimitive.int
            val icon = sheet.getSubimage(coordinate("x"), coordinate("y"), coordinate("width"), coordinate("height"))
            val pixels = icon.getRGB(0, 0, icon.width, icon.height, null, 0, icon.width)
            val sdf = rect.jsonObject["sdf"]?.jsonPrimitive?.boolean == true
            assertWithMessage(key).that(sdf).isEqualTo(key in hiking)
            val threshold = if (sdf) 191 else 0
            assertWithMessage(key).that(pixels.any { (it ushr 24) > threshold }).isTrue()
        }
    }

    private fun rules(): List<JsonElement> {
        val stream = checkNotNull(javaClass.getResourceAsStream("/openhikes-point-rules.json"))
        val table = stream.bufferedReader().use { Json.parseToJsonElement(it.readText()) }
        return table.jsonObject.getValue("entries").jsonArray
    }
}
