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
    // Place marks are keyed by content. Recovery needs the stable IDs to distinguish
    // an edit to the same place from a deletion followed by an unrelated addition.
    fun placeIdsByDigest(): Map<String, String> = hike?.places.orEmpty().associate { it.digest() to it.id }

    internal fun sources(): List<DriveHike> = when {
        hike == null -> emptyList()
        version.branches.isEmpty() -> listOf(this)
        else -> {
            val lines = mutableMapOf<String, ArchivedHike>()
            version.branches.map { it.expand(this, lines) }
        }
    }

    companion object {
        const val FORMAT = 1
        internal const val MAX_WRITERS = 256

        /** Only an actual local deletion of a previously synced hike may mint a tombstone. */
        fun changed(id: String, hike: ArchivedHike?, base: DriveVersion?, replica: String): DriveHike {
            require(hike?.id == id || (hike == null && base != null))
            val known = base ?: DriveVersion(emptyMap(), emptyMap())
            val parts = hike?.fingerprints().orEmpty()
            val next = known.changed(parts, replica, hike)
            return DriveHike(FORMAT, id, next, hike)
        }

        /** Discard ancestors before merging. Equal versions can follow an interrupted upload. */
        fun merge(records: List<DriveHike>): DriveHike {
            require(records.isNotEmpty() && records.all { it.id == records.first().id })
            val current = records.filter { item -> records.none { it.version.succeeds(item.version) } }
                .groupBy { it.version.clock }.values.map(::sameClock)
            require(current.none { it.version.needsBranches })
            return current.singleOrNull() ?: mergeConcurrent(current)
        }

        // Older builds compacted the same siblings without storing the surviving writes.
        // Recover those writes before merging any other head: the opaque aggregate's clock
        // would otherwise supersede them all. Defer any other collision without losing data.
        private fun sameClock(records: List<DriveHike>): DriveHike {
            val first = records.first()
            if (records.all { it == first }) return first
            val join = requireNotNull(records.firstOrNull { it.version.branches.isNotEmpty() })
            val opaque = join.copy(version = join.version.copy(branchDigest = null, branches = emptyList()))
            val legacy = opaque.copy(version = opaque.version.copy(retired = emptySet()))
            require(records.all { it == join || it == opaque || it == legacy })
            return join
        }

        internal fun mergeConcurrent(current: List<DriveHike>): DriveHike {
            val clock = current.map { it.version.clock }.fold(emptyMap<String, Long>()) { result, next ->
                result + next.mapValues { (writer, tick) -> maxOf(tick, result[writer] ?: 0L) }
            }
            require(clock.size <= MAX_WRITERS)
            // Only the latest tick per writer can support a live hike. A tombstone
            // retires every tick it saw, even when it arrives inside a live join.
            val retired = sortedSetOf<String>()
            for (record in current) {
                val version = record.version
                for (writer in version.retiredWriters()) {
                    if (version.clock[writer] == clock[writer]) retired.add(writer)
                }
            }
            val id = current.first().id
            if (retired.size == clock.size) {
                return DriveHike(FORMAT, id, DriveVersion(clock.toSortedMap(), emptyMap()), null)
            }
            // A join is a cache of its surviving writes. Compare their original clocks,
            // not the cache's clock, before resolving any field or merging lists.
            val candidates = current.flatMap { it.sources() }.filter { record ->
                record.version.clock.any { (writer, tick) -> writer !in retired && tick == clock[writer] }
            }.distinctBy { it.version }
            val live = candidates.filter { item -> candidates.none { it.version.succeeds(item.version) } }
            require(live.isNotEmpty() && live.size <= clock.size)
            return join(live, clock.toSortedMap(), retired)
        }

        private fun join(writes: List<DriveHike>, clock: Map<String, Long>, retired: Set<String>): DriveHike {
            val ordered = writes.associateBy { it.version.fingerprint() }.toSortedMap()
            val live = ordered.values.toList()
            val places = mergePlaces(live)
            val joined = mergeLive(live, places)
            val stamps = joined.fingerprints().mapValues { (part, digest) ->
                val latest = live.maxOf { it.version.parts.getValue(part).order }
                PartVersion(latest, digest)
            }
            val marks = places.values.associate { it.digest to it.mark }
            val result = DriveHike(FORMAT, joined.id, DriveVersion(clock, stamps, marks, retired), joined)
            val digest = MessageDigest.getInstance("SHA-256")
            for (key in ordered.keys) digest.update(key.encodeToByteArray())
            val lines = mutableSetOf<String>()
            val version = result.version.copy(
                branchDigest = digest.digest().toHexString(),
                branches = live.map { it.relativeTo(result, lines) }
            )
            return result.copy(version = version)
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

/** [checkpoint] keeps the identity of competing writes and leaves their payloads on Drive. */
@Serializable
data class DriveVersion(
    val clock: Map<String, Long>,
    val parts: Map<HikePart, PartVersion>,
    val places: Map<String, PlaceMark> = emptyMap(),
    // A tombstone implicitly retires its entire clock. Omit the field for ordinary
    // live records too, preserving the fingerprints of pre-existing receipts.
    val retired: Set<String> = emptySet(),
    val branchDigest: String? = null,
    val branches: List<DriveBranch> = emptyList()
) {
    // The local checkpoint binds the exact frontier without storing another route.
    fun checkpoint(): String = copy(branches = emptyList()).encode()

    val needsBranches: Boolean get() = branchDigest != null && branches.isEmpty()

    fun covers(other: DriveVersion): Boolean = succeeds(other) || fingerprint() == other.fingerprint()

    internal fun retiredWriters(): Set<String> = if (parts.isEmpty()) clock.keys else retired

    fun encode(): String = Json.encodeToString(this)

    fun contentDigest(): String = contentDigest(parts.mapValues { it.value.digest })

    // The same join can be published by phones that listed the files in opposite orders.
    fun fingerprint(): String {
        val ordered = places.toSortedMap().mapValues { (_, mark) ->
            mark.copy(
                others = mark.others.toSortedMap(),
                alternatives = mark.alternatives.map { it.copy(writes = it.writes.toSortedMap()) }
            )
        }
        val json = DriveVersion(
            clock.toSortedMap(),
            parts.toSortedMap(),
            ordered,
            retired.toSortedSet(),
            branchDigest
        ).encode()
        return MessageDigest.getInstance("SHA-256").digest(json.encodeToByteArray()).toHexString()
    }

    internal fun succeeds(other: DriveVersion): Boolean = clock.succeeds(other.clock)

    internal fun changed(digests: Map<HikePart, String>, replica: String, saved: ArchivedHike?): DriveVersion {
        if (digests == parts.mapValues { it.value.digest }) return this
        val next = clock + (replica to ((clock[replica] ?: 0L) + 1L))
        val order = next.values.sum()
        return DriveVersion(
            next,
            digests.mapValues { (part, digest) ->
                val before = parts[part]
                when {
                    before?.digest == digest -> before
                    // Keep the line's own order, so that any unseen edit of it outranks these values.
                    part == HikePart.TRAIL && before != null && saved?.onlyDerivedFrom(before.digest) == true ->
                        before.copy(digest = digest)
                    else -> PartVersion(order, digest)
                }
            },
            saved?.places.orEmpty().associate { place ->
                val digest = place.digest()
                digest to (places[digest] ?: PlaceMark(replica, next.getValue(replica)))
            },
            if (digests.isEmpty()) emptySet() else retiredWriters() - replica
        )
    }

    companion object {
        fun decode(json: String): DriveVersion = Json.decodeFromString(json)
    }
}

fun Map<String, Long>.succeeds(other: Map<String, Long>): Boolean =
    this != other && other.all { (writer, tick) -> (this[writer] ?: 0L) >= tick }

/** Each surviving concurrent write matters, even when two phones chose the same value. */
@Serializable
data class PlaceMark(
    val writer: String,
    val tick: Long,
    val others: Map<String, Long> = emptyMap(),
    val alternatives: List<PlaceAlternative> = emptyList()
) {
    internal fun writes() = others + (writer to tick)
}

@Serializable
data class PlaceAlternative(val place: ArchivedPlace, val writes: Map<String, Long>)

private data class PlaceEdit(val place: ArchivedPlace, val digest: String, val mark: PlaceMark)

/** Keep the alternatives behind the displayed value until a write has observed them. */
private fun DriveHike.placeValues(): Map<String, PlaceAlternative> = buildMap {
    for (place in checkNotNull(hike).places) {
        val digest = place.digest()
        val mark = version.places.getValue(digest)
        put(digest, PlaceAlternative(place, mark.writes()))
        for (other in mark.alternatives) put(other.place.digest(), other)
    }
}

/**
 * An absent write was removed only if the other phone had seen it. Group surviving writes
 * by value before choosing which to display per ID. Deleting a winner on one phone can then
 * reveal another phone's unseen edit, even after an intermediate reader compacted the files.
 */
private fun mergePlaces(live: List<DriveHike>): Map<String, PlaceEdit> {
    val versions = live.map { it.version.clock to it.placeValues() }
    val surviving = mutableMapOf<String, PlaceAlternative>()
    for ((_, values) in versions) {
        for ((digest, edit) in values) {
            val writes = edit.writes.filter { (writer, tick) ->
                versions.none { (clock, seen) ->
                    (clock[writer] ?: 0L) >= tick && seen[digest]?.writes?.get(writer) != tick
                }
            }
            if (writes.isNotEmpty()) {
                surviving[digest] = edit.copy(writes = surviving[digest]?.writes.orEmpty() + writes)
            }
        }
    }
    return surviving.entries.groupBy { it.value.place.id }.mapValues { (_, entries) ->
        val sorted = entries.sortedByDescending { it.key }
        val (digest, winner) = sorted.first()
        val writer = winner.writes.keys.min()
        val alternatives = sorted.drop(1).map { it.value }
        val mark = PlaceMark(writer, winner.writes.getValue(writer), winner.writes - writer, alternatives)
        PlaceEdit(winner.place, digest, mark)
    }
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
 * Heights and breakdowns the app works out for a line are no edit: they take the order the line
 * already had. They stay part of its digest, so a merge takes them only with that very line.
 */
internal fun ArchivedHike.fingerprints(sharedLine: String? = null): Map<HikePart, String> {
    require(photos.isEmpty() && pendingCommunityPhotos.isEmpty() && !commonsPhotosAsked)
    val fields = ArchivedHike(id, title = "", distanceMeters = 0.0, dateEpochMillis = 0L)
    return mapOf(
        HikePart.TRAIL to (sharedLine ?: line().digest()),
        HikePart.NAME to fields.copy(customName = customName).digest(),
        HikePart.STYLE to fields.copy(style = style).digest(),
        HikePart.FOLLOW to fields.copy(autoFollowEnabled = autoFollowEnabled).digest(),
        HikePart.PLACES to fields.copy(places = places).digest(),
        HikePart.WALKS to fields.copy(walks = walks).digest()
    )
}

internal fun ArchivedHike.line() = copy(
    customName = null,
    style = ArchivedRouteStyle(),
    autoFollowEnabled = true,
    places = emptyList(),
    walks = walks.filter { it.isRecording }
)

/**
 * Whether this is the line digested as [base], with nothing but values the app has worked out
 * since. It fills heights only where a line had none at all and measures a line only while a
 * breakdown is missing, so taking them off again gives back the exact line without having kept
 * it. A value that replaced an earlier one cannot be told from an edit, and counts as one.
 */
private fun ArchivedHike.onlyDerivedFrom(base: String): Boolean {
    var lines = listOf(line())
    if (surfaceMetersByCategory.isNotEmpty()) {
        lines = lines + lines.map { it.copy(surfaceMetersByCategory = emptyMap()) }
    }
    if (difficultyMetersByGrade.isNotEmpty()) {
        lines = lines + lines.map { it.copy(difficultyMetersByGrade = emptyMap()) }
    }
    if (route.any { it.elevationMeters != null }) {
        val flat = route.map { it.copy(elevationMeters = null) }
        lines = lines + lines.map { it.copy(route = flat) }
    }
    return lines.drop(1).any { it.digest() == base }
}

/** Compare the synchronized content without considering writer IDs, edit order or SQLite tokens. */
fun ArchivedHike.driveContentDigest(): String = contentDigest(fingerprints())

private fun contentDigest(parts: Map<HikePart, String>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (part in HikePart.entries) digest.update(parts.getValue(part).encodeToByteArray())
    return digest.digest().toHexString()
}

private fun ArchivedHike.digest(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    LibraryArchiveCodec.encodeHike(this, DigestOutputStream(OutputStream.nullOutputStream(), digest))
    return digest.digest().toHexString()
}
