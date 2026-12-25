package app.openhikes.core.common.links

import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.TextBound
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.Mercator
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.WalkingTimeEstimate
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.HexFormat
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** What a link's document is made from. */
data class HikeLinkSource(
    val title: String,
    val dateEpochMillis: Long,
    /** Where the hike's day is read: the phone's. */
    val zoneId: ZoneId,
    /** Whether OpenHikes recorded the line, on the phone or the watch. */
    val recorded: Boolean,
    val tintHex: String,
    val route: List<RouteCoordinate>,
    val distanceMeters: Double,
    /** In the order the hike's screen lists them, each with the name it is shown by there. */
    val places: List<Pair<TrailPoint, String>>,
    /** What a hike with no name is called. */
    val untitled: String
)

/**
 * What a link holds: the document openhikes.app and both apps read, "openhikes.share" version 1,
 * which [SharedHikeDocument] says more about. A port of the iOS app's `HikeLinkDocument`; what
 * follows is only what the app decides inside the rules.
 *
 * - The hike's day goes without its time, so a recipient never learns when the hiker left home.
 * - No identifier goes, neither the hike's nor the phone's.
 * - Nor do the GPX file's author and keywords, the description, the photographs, the raw and
 *   original lines, or the edit history.
 * - `sharedBy` and `notes` are always `null`: the app asks for neither, so nothing the hiker typed
 *   for them could leave.
 *
 * @property bytes The document in UTF-8, thinned to fit what a reader takes.
 * @property digest The SHA-256 of [bytes] in hex, which says whether a hike changed since.
 */
class HikeLinkDocument private constructor(val bytes: ByteArray) {
    val digest: String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    companion object {
        private const val UNMARKED_KIND = "place"
        private const val MAXIMUM_NOTE_CHARACTERS = 1_024
        private const val HEX_DIGITS = 6
        private val TINT = Regex("#[0-9A-Fa-f]{6,8}")

        /** Half the document, so the line keeps the other half to be thinned into. */
        private const val MAXIMUM_PLACE_BYTES = SharedHikeDocument.MAXIMUM_BYTES / 2

        /**
         * Tried longest first, while the places weigh too much: every note is cut to the same
         * length, so no place loses its note to another's.
         */
        private val NOTE_STEPS =
            listOf(MAXIMUM_NOTE_CHARACTERS, MAXIMUM_NOTE_CHARACTERS / 4, MAXIMUM_NOTE_CHARACTERS / 16, 0)

        /**
         * How much further than the overshoot each thinning goes, so the next try does not land a
         * byte over.
         */
        private const val THINNING_MARGIN = 1.05

        /**
         * The document for [source], or `null` for a line of fewer than two points on the map,
         * which a reader would refuse.
         */
        fun of(source: HikeLinkSource): HikeLinkDocument? {
            val route = onTheMap(source.route)
            if (route.size < 2) return null
            val statistics = HikeRouteStatistics.from(source.distanceMeters, route)
            val isWalk = statistics.durationSeconds != null
            val fields = linkedMapOf<String, JsonElement>(
                "format" to JsonPrimitive(SharedHikeDocument.FORMAT),
                "version" to JsonPrimitive(SharedHikeDocument.VERSION),
                "title" to JsonPrimitive(HikeTitle.bounded(source.title) ?: source.untitled),
                "date" to JsonPrimitive(dayOf(source)),
                "kind" to JsonPrimitive(if (isWalk) "walk" else "trail"),
                "recorded" to JsonPrimitive(source.recorded),
                "sharedBy" to JsonNull,
                "notes" to JsonNull,
                "tint" to JsonPrimitive(tintOf(source.tintHex)),
                "figures" to figures(source.distanceMeters, statistics, isWalk),
                "places" to fitted(source.places)
            )
            return HikeLinkDocument(fitted(fields, route, isWalk))
        }

        /**
         * The points a reader can place. A pause that opened at a point left out opens at the next
         * one kept, so the stretches either side of it are never joined.
         */
        private fun onTheMap(route: List<RouteCoordinate>): List<RouteCoordinate> {
            var owesPause = false
            return route.mapNotNull { point ->
                val opensStretch = owesPause || point.isPauseBoundary
                val isKept = Mercator.isRepresentable(point.latitude, point.longitude)
                owesPause = opensStretch && !isKept
                when {
                    !isKept -> null
                    opensStretch -> point.copy(boundary = RouteBoundary.PAUSED)
                    else -> point
                }
            }
        }

        /**
         * The document's bytes, with its line thinned until they fit. The figures stay the whole
         * line's.
         *
         * Each try asks for fewer points by how far over the last one was, so a long recording
         * fits in a few. One that would pass below the points that draw every run asks for exactly
         * those first, or runs would give way that all fit.
         */
        private fun fitted(fields: Map<String, JsonElement>, route: List<RouteCoordinate>, isWalk: Boolean): ByteArray {
            var line = HikeLinkLine.thinned(route, SharedHikeDocument.MAXIMUM_POINTS)
            val anchors by lazy(LazyThreadSafetyMode.NONE) { HikeLinkLine.anchorCount(route) }
            while (true) {
                val bytes = JsonObject(fields + ("line" to HikeLinkLine.write(line, isWalk))).toString().toByteArray()
                // The places take at most half the document, so two points always fit.
                if (bytes.size <= SharedHikeDocument.MAXIMUM_BYTES || line.size <= 2) return bytes
                val overBy = bytes.size.toDouble() / SharedHikeDocument.MAXIMUM_BYTES
                val fewer = min(line.size - 1, (line.size / (overBy * THINNING_MARGIN)).toInt())
                val budget = if (anchors in (fewer + 1) until line.size) anchors else fewer
                line = HikeLinkLine.thinned(route, budget)
            }
        }

        private fun dayOf(source: HikeLinkSource): String =
            Instant.ofEpochMilli(source.dateEpochMillis).atZone(source.zoneId).toLocalDate()
                .format(DateTimeFormatter.ISO_LOCAL_DATE)

        /** Without any alpha, or the default for a stored value that is not a color. */
        private fun tintOf(hex: String): String =
            if (TINT.matches(hex)) hex.take(HEX_DIGITS + 1).uppercase(Locale.ROOT) else RouteTint.DEFAULT_HEX

        /**
         * In whole meters and seconds, as the hike's screen shows them: a duration and a moving
         * time for a walk, and for a trail with heights the time [WalkingTimeEstimate] gives it.
         */
        private fun figures(distanceMeters: Double, statistics: HikeRouteStatistics, isWalk: Boolean): JsonObject {
            val ascent = statistics.elevationGainMeters?.roundToLong()
            val descent = statistics.elevationLossMeters?.roundToLong()
            return buildJsonObject {
                put("distanceMeters", whole(distanceMeters.takeIf(Double::isFinite)?.let { max(0.0, it) }))
                put("ascentMeters", JsonPrimitive(ascent))
                put("descentMeters", JsonPrimitive(descent))
                put("highestMeters", whole(statistics.maxElevationMeters))
                put("lowestMeters", whole(statistics.minElevationMeters))
                put("durationSeconds", whole(statistics.durationSeconds.takeIf { isWalk }))
                put("movingSeconds", whole(statistics.movingDurationSeconds.takeIf { isWalk }))
                put("estimatedSeconds", whole(if (isWalk) null else estimate(distanceMeters, ascent, descent)))
            }
        }

        private fun estimate(distanceMeters: Double, ascent: Long?, descent: Long?): Double? =
            if (distanceMeters > 0 && ascent != null && descent != null) {
                WalkingTimeEstimate.seconds(distanceMeters, ascent.toDouble(), descent.toDouble())
            } else {
                null
            }

        private fun whole(value: Double?): JsonPrimitive = JsonPrimitive(value?.roundToLong())

        /**
         * [places] as a reader takes them, on the map and at most as many as it reads, within
         * [MAXIMUM_PLACE_BYTES]: their notes cut shorter until they fit, and, where names alone do
         * not, the first places along the line that do.
         */
        private fun fitted(places: List<Pair<TrailPoint, String>>): JsonArray {
            val taken = places
                .filter { (place) -> Mercator.isRepresentable(place.coordinate.latitude, place.coordinate.longitude) }
                .take(SharedHikeDocument.MAXIMUM_PLACES)
            for (characters in NOTE_STEPS) {
                val written = JsonArray(taken.mapNotNull { (place, name) -> written(place, name, characters) })
                if (weightOf(written) <= MAXIMUM_PLACE_BYTES) return written
            }
            var weight = 0
            return JsonArray(
                taken.mapNotNull { (place, name) -> written(place, name, noteCharacters = 0) }
                    .takeWhile { place ->
                        weight += weightOf(place) + 1
                        weight <= MAXIMUM_PLACE_BYTES
                    }
            )
        }

        private fun weightOf(element: JsonElement): Int = element.toString().toByteArray().size

        /** `null` for a place whose name has nothing a reader could show. */
        private fun written(place: TrailPoint, name: String, noteCharacters: Int): JsonObject? {
            val title = HikeTitle.bounded(name) ?: return null
            val note = if (noteCharacters > 0) BoundedText.bounded(place.note, TextBound(noteCharacters)) else null
            return buildJsonObject {
                put("latitude", JsonPrimitive(place.coordinate.latitude))
                put("longitude", JsonPrimitive(place.coordinate.longitude))
                put("name", JsonPrimitive(title))
                put("kind", JsonPrimitive(place.symbolKind?.rawValue?.lowercase(Locale.ROOT) ?: UNMARKED_KIND))
                put("note", JsonPrimitive(note))
            }
        }
    }
}
