package app.openhikes.core.common.links

import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.TextBound
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.SharedHikeFigures
import app.openhikes.core.model.SharedHikeKind
import app.openhikes.core.model.SharedHikePlace
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.DateTimeException
import java.time.LocalDate
import java.util.Locale
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** What reading a shared hike's document came to. */
sealed interface SharedHikeDocumentRead {
    data class Read(val hike: SharedHike) : SharedHikeDocumentRead

    /** The format is "openhikes.share", in a version later than this reader knows. */
    data object NewerVersion : SharedHikeDocumentRead

    /** The document breaks a rule; [reason] names the field, for whoever debugs an encoder. */
    data class Refused(val reason: String) : SharedHikeDocumentRead
}

/**
 * The strict reader of a shared hike's document: "openhikes.share", version 1, as the header of
 * the OpenHikes Web repository's `src/lib/hikes/share-document.ts` specifies it and as the iOS app
 * writes it (`HikeLinkDocument`). It is held to the web's golden documents.
 *
 * It refuses, rather than repairs, anything that breaks a rule: a document over 512 KiB, text that
 * is not JSON, another format, a version it does not know, a missing key, a text outside its
 * length, a day that is not on the calendar, a point off the globe, a height no place on Earth
 * has, a clock that runs backwards, breaks out of order, more than 150,000 points or 500 places,
 * and a number that is not a finite JSON number. Keys it does not know are ignored, as the format
 * asks. A break starts a new stretch after a pause: it becomes a [RouteBoundary.PAUSED] point,
 * so the two stretches are never joined into one line or one distance.
 *
 * Texts are counted in extended grapheme clusters after trimming what the iOS app trims, and then
 * kept as the app keeps any title ([HikeTitle.bounded]), which also holds them to 512 bytes.
 */
object SharedHikeDocument {
    const val FORMAT = "openhikes.share"
    const val VERSION = 1
    const val MAXIMUM_BYTES = 524_288
    const val MAXIMUM_POINTS = 150_000
    const val MAXIMUM_PLACES = 500

    private val TITLE = ShareTextRule(minimum = 1, maximum = 128)
    private val SHARED_BY = ShareTextRule(minimum = 1, maximum = 64)
    private val NOTES = ShareTextRule(minimum = 1, maximum = 4096)
    private val PLACE_KIND = ShareTextRule(minimum = 1, maximum = 32)
    private val PLACE_NOTE = ShareTextRule(minimum = 1, maximum = 1024)
    private val DAY = Regex("([0-9]{4})-([0-9]{2})-([0-9]{2})")
    private val TINT = Regex("#[0-9A-Fa-f]{6}")

    /** The document in [bytes], which must be UTF-8 and at most [MAXIMUM_BYTES] long. */
    fun read(bytes: ByteArray): SharedHikeDocumentRead {
        val text = if (bytes.size > MAXIMUM_BYTES) null else utf8(bytes)
        return when {
            bytes.size > MAXIMUM_BYTES -> TOO_LARGE
            text == null -> SharedHikeDocumentRead.Refused("document is not UTF-8")
            else -> read(text)
        }
    }

    /** The document in [text], which may be anything at all. */
    fun read(text: String): SharedHikeDocumentRead {
        // A UTF-8 encoding is never shorter than the UTF-16 it came from: a text too long in
        // characters is refused before it is encoded.
        val tooLarge = text.length > MAXIMUM_BYTES || text.toByteArray(Charsets.UTF_8).size > MAXIMUM_BYTES
        val element = if (tooLarge) null else parsed(text)
        return when {
            tooLarge -> TOO_LARGE
            element == null -> SharedHikeDocumentRead.Refused("document is not JSON")
            else -> try {
                readChecked(element)
            } catch (unreadable: UnreadableShareDocument) {
                SharedHikeDocumentRead.Refused(unreadable.message.orEmpty())
            }
        }
    }

    private val TOO_LARGE = SharedHikeDocumentRead.Refused("document is larger than 512 KiB")

    private fun utf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

    private fun parsed(text: String): JsonElement? = try {
        Json.parseToJsonElement(text)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun readChecked(element: JsonElement): SharedHikeDocumentRead {
        val fields = ShareFields("document", element)
        if (ShareFields.stringOf(fields["format"]) != FORMAT) refuse("document.format", "is not \"$FORMAT\"")
        val version = ShareFields.numberOf(fields["version"])
        // Only a whole number past this one is a later version; 1.5 is no version at all.
        if (version != null && version > VERSION && version == Math.floor(version)) {
            return SharedHikeDocumentRead.NewerVersion
        }
        if (version != VERSION.toDouble()) refuse("document.version", "is not a version this reader knows")
        val kind = when ((fields["kind"] as? JsonPrimitive)?.takeIf { it.isString }?.content) {
            "walk" -> SharedHikeKind.WALK
            "trail" -> SharedHikeKind.TRAIL
            else -> refuse("document.kind", "is not \"walk\" or \"trail\"")
        }
        val line = ShareLine.read(fields.objectAt("line"))
        if (kind == SharedHikeKind.TRAIL && line.seconds != null) refuse("document.line.seconds", "is set on a trail")
        val hike = SharedHike(
            title = kept(fields.textAt("title", TITLE), "document.title"),
            day = readDay(fields),
            kind = kind,
            recorded = fields.booleanAt("recorded"),
            sharedBy = fields.optionalTextAt("sharedBy", SHARED_BY)?.let { BoundedText.bounded(it, TextBound.CREDIT) },
            notes = fields.optionalTextAt("notes", NOTES)?.let { BoundedText.bounded(it, TextBound.NOTES) },
            tintHex = readTint(fields),
            route = line.route,
            secondsFromStart = line.seconds,
            figures = readFigures(fields.objectAt("figures")),
            places = readPlaces(fields)
        )
        return SharedHikeDocumentRead.Read(hike)
    }

    /** A text the reader took, as the app keeps a title; one the app would keep as nothing is refused. */
    private fun kept(text: String, path: String): String = HikeTitle.bounded(text) ?: refuse(path, "is blank")

    private fun readDay(fields: ShareFields): LocalDate {
        val text = ShareFields.stringOf(fields["date"])
        val parts = text?.let(DAY::matchEntire) ?: refuse("document.date", "is not YYYY-MM-DD")
        val (year, month, day) = parts.destructured
        return try {
            LocalDate.of(year.toInt(), month.toInt(), day.toInt())
        } catch (_: DateTimeException) {
            refuse("document.date", "is not a day of the calendar")
        }
    }

    private fun readTint(fields: ShareFields): String {
        val tint =
            ShareFields.stringOf(fields["tint"])?.takeIf(TINT::matches) ?: refuse("document.tint", "is not #RRGGBB")
        return tint.uppercase(Locale.ROOT)
    }

    private fun readFigures(fields: ShareFields): SharedHikeFigures {
        val figure = { key: String -> fields.optionalNumberAt(key, minimum = 0.0) }
        val height = { key: String -> fields.optionalNumberAt(key, minimum = Double.NEGATIVE_INFINITY) }
        return SharedHikeFigures(
            distanceMeters = figure("distanceMeters"),
            ascentMeters = figure("ascentMeters"),
            descentMeters = figure("descentMeters"),
            highestMeters = height("highestMeters"),
            lowestMeters = height("lowestMeters"),
            durationSeconds = figure("durationSeconds"),
            movingSeconds = figure("movingSeconds"),
            estimatedSeconds = figure("estimatedSeconds")
        )
    }

    private fun readPlaces(fields: ShareFields): List<SharedHikePlace> {
        val entries = fields.arrayAt("places")
        if (entries.size > MAXIMUM_PLACES) refuse("document.places", "has more than $MAXIMUM_PLACES places")
        return entries.mapIndexed { index, entry ->
            val path = "document.places[$index]"
            val place = ShareFields(path, entry)
            val latitude = place.numberAt("latitude", minimum = GeoCoordinate.MIN_LATITUDE)
            val longitude = place.numberAt("longitude", minimum = GeoCoordinate.MIN_LONGITUDE)
            if (!GeoCoordinate.isOnGlobe(latitude, longitude)) refuse(path, "is off the globe")
            SharedHikePlace(
                coordinate = GeoCoordinate(latitude = latitude, longitude = longitude),
                name = kept(place.textAt("name", TITLE), "$path.name"),
                kind = place.textAt("kind", PLACE_KIND),
                note = place.optionalTextAt("note", PLACE_NOTE)?.let {
                    BoundedText.bounded(it, TextBound(PLACE_NOTE.maximum))
                }
            )
        }
    }
}
