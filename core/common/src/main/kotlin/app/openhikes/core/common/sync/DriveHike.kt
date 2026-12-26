package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPlace
import app.openhikes.core.common.backup.ArchivedRouteStyle
import app.openhikes.core.common.backup.ArchivedWalk
import app.openhikes.core.common.backup.LibraryArchiveCodec
import app.openhikes.core.model.TrailWalkEndReason
import java.io.IOException
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One immutable Drive file per revision of a finished hike. A deletion is an explicit version
 * with a null hike. Neither an empty listing nor a missing local row is a deletion.
 *
 * The version vector records what each writer had seen. Two phones can both publish after
 * reading the same file. Each removes only files it read, so the next reader sees both edits.
 * A deletion supersedes only versions it knew about. A concurrent edit or a new walk survives.
 */
@Serializable
data class DriveHike(val format: Int, val id: String, val version: DriveVersion, val hike: ArchivedHike?) {
    companion object {
        const val FORMAT = 1

        /** Only an actual local deletion of a previously synced hike may mint a tombstone. */
        fun changed(id: String, hike: ArchivedHike?, base: DriveVersion?, replica: String): DriveHike {
            require(hike?.id == id || (hike == null && base != null))
            val known = base ?: DriveVersion(emptyMap(), emptyMap())
            val parts = hike?.fingerprints().orEmpty()
            val next = known.changed(parts, replica, hike?.places.orEmpty())
            return DriveHike(FORMAT, id, next, hike)
        }

        /** Discard ancestors before merging. Equal versions can follow an interrupted upload. */
        fun merge(records: List<DriveHike>): DriveHike {
            require(records.isNotEmpty() && records.all { it.id == records.first().id })
            val current = records.filter { item -> records.none { it.version.succeeds(item.version) } }
            if (current.size == 1) return current.single()
            val live = current.filter { it.hike != null }
            val clock = current.map { it.version.clock }.fold(emptyMap<String, Long>()) { result, next ->
                result + next.mapValues { (writer, tick) -> maxOf(tick, result[writer] ?: 0L) }
            }
            val places = mergePlaces(live)
            val joined = live.takeIf { it.isNotEmpty() }?.let { mergeLive(it, places) }
            val stamps = joined?.fingerprints()?.mapValues { (part, digest) ->
                val latest = live.maxOf { it.version.parts.getValue(part).order }
                PartVersion(latest, digest)
            }.orEmpty()
            val marks = places.values.associate { it.digest to it.mark }
            return DriveHike(FORMAT, current.first().id, DriveVersion(clock, stamps, marks), joined)
        }

        private fun mergeLive(live: List<DriveHike>, places: Map<String, PlaceEdit>): ArchivedHike {
            fun newest(part: HikePart): ArchivedHike = checkNotNull(
                live.maxWith(
                    compareBy<DriveHike> { it.version.parts.getValue(part).order }
                        .thenBy { it.version.parts.getValue(part).digest }
                ).hike
            )

            val trail = newest(HikePart.TRAIL)
            return trail.copy(
                customName = newest(HikePart.NAME).customName,
                style = newest(HikePart.STYLE).style,
                autoFollowEnabled = newest(HikePart.FOLLOW).autoFollowEnabled,
                places = orderedPlaces(newest(HikePart.PLACES).places, places),
                walks = mergeWalks(live, trail)
            )
        }

        private fun mergeWalks(live: List<DriveHike>, trail: ArchivedHike): List<ArchivedWalk> {
            val walks = mutableMapOf<String, ArchivedWalk>()
            val recorded = trail.walks.filter { it.isRecording }.mapTo(hashSetOf()) { it.id }
            for (record in live) {
                val hike = checkNotNull(record.hike)
                for (walk in hike.walks) {
                    // Trimming or restoring a recording rewrites its own walk. Keep that
                    // distance and coverage with the line they describe.
                    if (walk.isRecording && walk.id in recorded && hike !== trail) continue
                    val previous = walks.put(walk.id, walk)
                    if (previous != null && previous != walk) throw IOException("Conflicting walk IDs")
                }
            }
            return walks.values.sortedWith(compareBy<ArchivedWalk> { it.startedAtEpochMillis }.thenBy { it.id })
        }
    }
}

/** Small enough to checkpoint without keeping a second copy of the hiker's line. */
@Serializable
data class DriveVersion(
    val clock: Map<String, Long>,
    val parts: Map<HikePart, PartVersion>,
    val places: Map<String, PlaceMark> = emptyMap()
) {
    fun encode(): String = Json.encodeToString(this)

    internal fun succeeds(other: DriveVersion): Boolean = clock != other.clock &&
        other.clock.all { (writer, tick) -> (clock[writer] ?: 0L) >= tick }

    internal fun changed(digests: Map<HikePart, String>, replica: String, saved: List<ArchivedPlace>): DriveVersion {
        if (digests == parts.mapValues { it.value.digest }) return this
        val next = clock + (replica to ((clock[replica] ?: 0L) + 1L))
        val order = next.values.sum()
        return DriveVersion(
            next,
            digests.mapValues { (part, digest) ->
                parts[part]?.takeIf { it.digest == digest } ?: PartVersion(order, digest)
            },
            saved.associate { place ->
                val digest = place.digest()
                digest to (places[digest] ?: PlaceMark(replica, next.getValue(replica)))
            }
        )
    }

    companion object {
        fun decode(json: String): DriveVersion = Json.decodeFromString(json)
    }
}

/** The write that introduced a particular place value, including its stable ID. */
@Serializable
data class PlaceMark(val writer: String, val tick: Long)

private data class PlaceEdit(val place: ArchivedPlace, val digest: String, val mark: PlaceMark)

/**
 * An absent value was removed only if the other phone had already seen its write. A change
 * to the same ID gets a fresh mark, so an unseen edit survives a removal. No deleted notes
 * or growing list of deleted IDs is needed. Break ties between concurrent edits by digest.
 */
private fun mergePlaces(live: List<DriveHike>): Map<String, PlaceEdit> {
    val result = mutableMapOf<String, PlaceEdit>()
    val order = compareBy<PlaceEdit>({ it.digest }, { it.mark.writer }, { it.mark.tick })
    for (record in live) {
        for (place in checkNotNull(record.hike).places) {
            val digest = place.digest()
            val mark = record.version.places.getValue(digest)
            val removed = live.any {
                val seen = (it.version.clock[mark.writer] ?: 0L) >= mark.tick
                seen && it.version.places[digest] != mark
            }
            if (!removed) {
                val edit = PlaceEdit(place, digest, mark)
                result.merge(place.id, edit) { a, b -> maxOf(a, b, order) }
            }
        }
    }
    return result
}

private fun orderedPlaces(preferred: List<ArchivedPlace>, edits: Map<String, PlaceEdit>): List<ArchivedPlace> {
    val positions = preferred.mapIndexed { index, place -> place.id to index }.toMap()
    return edits.values.map { it.place }.sortedWith(
        compareBy<ArchivedPlace> { positions[it.id] ?: Int.MAX_VALUE }.thenBy { it.id }
    )
}

internal fun ArchivedPlace.digest(): String =
    ArchivedHike(id, title = "", distanceMeters = 0.0, dateEpochMillis = 0L, places = listOf(this)).digest()

@Serializable
data class PartVersion(val order: Long, val digest: String)

enum class HikePart { TRAIL, NAME, STYLE, FOLLOW, PLACES, WALKS }

private val ArchivedWalk.isRecording: Boolean get() = endReason == TrailWalkEndReason.RECORDED.storedId

/**
 * A rename made offline and a style change on another phone can both land. A walk is never a
 * route edit. The logical order of a change is the number of changes it has seen, with the
 * digest breaking ties for simultaneous edits of the same field. No phone clock participates.
 */
internal fun ArchivedHike.fingerprints(): Map<HikePart, String> {
    require(photos.isEmpty() && pendingCommunityPhotos.isEmpty() && !commonsPhotosAsked)
    val line = copy(
        customName = null,
        style = ArchivedRouteStyle(),
        autoFollowEnabled = true,
        places = emptyList(),
        walks = walks.filter { it.isRecording }
    )
    val fields = ArchivedHike(id, title = "", distanceMeters = 0.0, dateEpochMillis = 0L)
    return mapOf(
        HikePart.TRAIL to line.digest(),
        HikePart.NAME to fields.copy(customName = customName).digest(),
        HikePart.STYLE to fields.copy(style = style).digest(),
        HikePart.FOLLOW to fields.copy(autoFollowEnabled = autoFollowEnabled).digest(),
        HikePart.PLACES to fields.copy(places = places).digest(),
        HikePart.WALKS to fields.copy(walks = walks).digest()
    )
}

private fun ArchivedHike.digest(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    LibraryArchiveCodec.encodeHike(this, DigestOutputStream(OutputStream.nullOutputStream(), digest))
    return digest.digest().toHexString()
}
