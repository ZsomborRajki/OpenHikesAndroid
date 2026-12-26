package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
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
            val next = known.changed(parts, replica)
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
            val joined = live.takeIf { it.isNotEmpty() }?.let(::mergeLive)
            val stamps = joined?.fingerprints()?.mapValues { (part, digest) ->
                val latest = live.maxOf { it.version.parts.getValue(part).order }
                PartVersion(latest, digest)
            }.orEmpty()
            return DriveHike(FORMAT, current.first().id, DriveVersion(clock, stamps), joined)
        }

        private fun mergeLive(live: List<DriveHike>): ArchivedHike {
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
                places = newest(HikePart.PLACES).places,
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
data class DriveVersion(val clock: Map<String, Long>, val parts: Map<HikePart, PartVersion>) {
    fun encode(): String = Json.encodeToString(this)

    internal fun succeeds(other: DriveVersion): Boolean = clock != other.clock &&
        other.clock.all { (writer, tick) -> (clock[writer] ?: 0L) >= tick }

    internal fun changed(digests: Map<HikePart, String>, replica: String): DriveVersion {
        if (digests == parts.mapValues { it.value.digest }) return this
        val next = clock + (replica to ((clock[replica] ?: 0L) + 1L))
        val order = next.values.sum()
        return DriveVersion(
            next,
            digests.mapValues { (part, digest) ->
                parts[part]?.takeIf { it.digest == digest } ?: PartVersion(order, digest)
            }
        )
    }

    companion object {
        fun decode(json: String): DriveVersion = Json.decodeFromString(json)
    }
}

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
