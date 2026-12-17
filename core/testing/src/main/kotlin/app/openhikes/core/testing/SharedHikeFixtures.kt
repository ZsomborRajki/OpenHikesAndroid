package app.openhikes.core.testing

import app.openhikes.core.model.SharedHikeLinkId
import kotlin.math.roundToLong
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Shared hike documents for tests: the golden "openhikes.share" documents the web's reader is
 * tested against, copied unchanged from the OpenHikes Web repository (`src/lib/hikes/fixtures/`,
 * also copied into the iOS repository's `OpenHikesTests/Hikes/Links/`), and an encoder written
 * apart from the app's reader so a test can build a document that breaks one rule at a time.
 *
 * Copy the goldens again when the web side writes new ones.
 */
object SharedHikeFixtures {
    /** A recorded walk with a pause after its 25th point, a name, notes, and two places. */
    const val THUMSEE_WALK = "thumsee-walk"

    /** A drawn trail without a clock, with one shelter. */
    const val DRAWN_TRAIL = "drawn-trail"

    /** An id of the right shape that no real link has. */
    val MADE_UP_ID: SharedHikeLinkId = requireNotNull(SharedHikeLinkId.parse("MadeUpTestId0000000000"))

    fun goldenBytes(name: String): ByteArray {
        val path = "/fixtures/links/$name.share.json"
        val stream = requireNotNull(SharedHikeFixtures::class.java.getResourceAsStream(path)) {
            "Missing bundled shared hike fixture: $path"
        }
        return stream.use { it.readBytes() }
    }

    fun goldenText(name: String): String = goldenBytes(name).decodeToString()

    /** A golden document as a JSON object, for a test to change one field of. */
    fun goldenObject(name: String): JsonObject = Json.parseToJsonElement(goldenText(name)).jsonObject

    /** [document] with [key] set to [value] at the top level, or inside [inside] when given. */
    fun replacing(document: JsonObject, key: String, value: JsonElement, inside: String? = null): String {
        val changed = if (inside == null) {
            JsonObject(document + (key to value))
        } else {
            val nested = document.getValue(inside).jsonObject
            JsonObject(document + (inside to JsonObject(nested + (key to value))))
        }
        return changed.toString()
    }

    /** [document] without [key] at the top level, or inside [inside] when given. */
    fun removing(document: JsonObject, key: String, inside: String? = null): String {
        val changed = if (inside == null) {
            JsonObject(document - key)
        } else {
            val nested = document.getValue(inside).jsonObject
            JsonObject(document + (inside to JsonObject(nested - key)))
        }
        return changed.toString()
    }

    /** [points] as a polyline at six decimals, latitude then longitude. */
    fun encodeCoordinates(points: List<Pair<Double, Double>>): String = buildString {
        var previousLatitude = 0L
        var previousLongitude = 0L
        for ((latitude, longitude) in points) {
            val scaledLatitude = (latitude * COORDINATE_FACTOR).roundToLong()
            val scaledLongitude = (longitude * COORDINATE_FACTOR).roundToLong()
            append(encodeDifference(scaledLatitude - previousLatitude))
            append(encodeDifference(scaledLongitude - previousLongitude))
            previousLatitude = scaledLatitude
            previousLongitude = scaledLongitude
        }
    }

    /** [values] as one integer stream. */
    fun encodeIntegers(values: List<Long>): String = buildString {
        var previous = 0L
        for (value in values) {
            append(encodeDifference(value - previous))
            previous = value
        }
    }

    private fun encodeDifference(difference: Long): String = buildString {
        var remaining = if (difference < 0) -2 * difference - 1 else 2 * difference
        while (remaining >= CONTINUES) {
            append((((remaining % CHUNK_SIZE).toInt() or CONTINUES) + CHARACTER_OFFSET).toChar())
            remaining /= CHUNK_SIZE
        }
        append((remaining.toInt() + CHARACTER_OFFSET).toChar())
    }

    private const val COORDINATE_FACTOR = 1e6
    private const val CHARACTER_OFFSET = 63
    private const val CONTINUES = 0x20
    private const val CHUNK_SIZE = 32L
}
