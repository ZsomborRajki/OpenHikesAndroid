package app.openhikes.core.common.backup

import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.TrailPlaceOsm
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

/**
 * JSON encoding of [LibraryArchiveManifest], [LibraryArchiveCompletion], and [ArchivedHike] records.
 *
 * Defaults are written so an old backup never takes a later version's defaults, nulls are left out,
 * unknown keys are ignored so a newer minor addition still reads, and non-finite numbers are allowed
 * through decoding so validation (not the parser) decides what a bad value costs.
 */
@OptIn(ExperimentalSerializationApi::class)
object LibraryArchiveCodec {
    private val json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = true
        coerceInputValues = true
        allowSpecialFloatingPointValues = true
    }

    fun encodeManifest(manifest: LibraryArchiveManifest): ByteArray =
        json.encodeToString(LibraryArchiveManifest.serializer(), manifest).toByteArray(Charsets.UTF_8)

    /** The manifest in [bytes], or `null` when they are not one. */
    fun decodeManifest(bytes: ByteArray): LibraryArchiveManifest? = try {
        json.decodeFromString(LibraryArchiveManifest.serializer(), bytes.toString(Charsets.UTF_8))
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    fun encodeCompletion(completion: LibraryArchiveCompletion): ByteArray =
        json.encodeToString(LibraryArchiveCompletion.serializer(), completion).toByteArray(Charsets.UTF_8)

    /** The completion record in [bytes], or `null` when they are not one. */
    fun decodeCompletion(bytes: ByteArray): LibraryArchiveCompletion? = try {
        json.decodeFromString(LibraryArchiveCompletion.serializer(), bytes.toString(Charsets.UTF_8))
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Streams [hike] into [output] without closing it. */
    fun encodeHike(hike: ArchivedHike, output: OutputStream) {
        json.encodeToStream(ArchivedHike.serializer(), hike, NonClosingOutputStream(output))
    }

    /** The hike record read from [input], or `null` when it is malformed. */
    fun decodeHike(input: InputStream): ArchivedHike? = try {
        json.decodeFromStream(ArchivedHike.serializer(), input)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    fun encodeRouteEdit(edit: RouteEdit): JsonElement = json.encodeToJsonElement(RouteEdit.serializer(), edit)

    fun decodeRouteEdit(element: JsonElement): RouteEdit? = decodeElement(element) {
        json.decodeFromJsonElement(RouteEdit.serializer(), it)
    }

    fun encodeOsm(osm: TrailPlaceOsm): JsonElement = json.encodeToJsonElement(TrailPlaceOsm.serializer(), osm)

    fun decodeOsm(element: JsonElement): TrailPlaceOsm? = decodeElement(element) {
        json.decodeFromJsonElement(TrailPlaceOsm.serializer(), it)
    }

    private inline fun <T> decodeElement(element: JsonElement, decode: (JsonElement) -> T): T? = try {
        decode(element)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Keeps a zip entry's stream open after the JSON writer is done with it. */
    private class NonClosingOutputStream(output: OutputStream) : FilterOutputStream(output) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
        }

        override fun close() {
            flush()
        }
    }
}
