package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPlace
import app.openhikes.core.common.backup.ArchivedRouteStyle
import kotlinx.serialization.Serializable

/**
 * One concurrent live write, relative to the displayed hike, never another merge tree.
 * Shared lines and walks are usually by far the largest fields. Keep only a different
 * line (including its recording walk) and refer to other walks by ID. Preserve the
 * writer's place order and marks even if another write hid or removed some of them.
 * When several writers used the same older line, the first includes it and the others
 * name its digest. Only an earlier full line may supply a reference.
 */
@Serializable
data class DriveBranch(
    val clock: Map<String, Long>,
    val orders: Map<HikePart, Long> = emptyMap(),
    val retired: Set<String> = emptySet(),
    val customName: String? = null,
    val style: ArchivedRouteStyle = ArchivedRouteStyle(),
    val follow: Boolean = true,
    val places: List<ArchivedPlace>? = null,
    val marks: Map<String, PlaceMark>? = null,
    val walks: List<String>? = null,
    val line: ArchivedHike? = null,
    val lineRef: String? = null
) {
    internal fun expand(join: DriveHike, lines: MutableMap<String, ArchivedHike>): DriveHike {
        val shown = requireNotNull(join.hike)
        require(line == null || lineRef == null)
        val alternate = line ?: lineRef?.let { requireNotNull(lines[it]) }
        val available = shown.walks.associateBy { it.id } + alternate?.walks.orEmpty().associateBy { it.id }
        val hike = (alternate ?: shown).copy(
            customName = customName,
            style = style,
            autoFollowEnabled = follow,
            places = places ?: shown.places,
            walks = walks?.map { requireNotNull(available[it]) } ?: shown.walks
        )
        if (line == null) require(hike.line().walks == (alternate ?: shown).line().walks)
        val shared = lineRef ?: join.version.lineDigest().takeIf { line == null }
        val parts = hike.fingerprints(shared).mapValues { (part, digest) ->
            PartVersion(orders[part] ?: join.version.parts.getValue(part).order, digest)
        }
        val version = DriveVersion(clock, parts, marks ?: join.version.places, retired)
        if (line != null) require(lines.put(version.lineDigest(), line) == null)
        return DriveHike(join.format, join.id, version, hike)
    }
}

internal fun DriveHike.relativeTo(join: DriveHike, lines: MutableSet<String>): DriveBranch {
    val source = checkNotNull(hike)
    val shown = checkNotNull(join.hike)
    val digest = version.lineDigest().takeUnless { it == join.version.lineDigest() }
    val includeLine = digest != null && lines.add(digest)
    return DriveBranch(
        clock = version.clock.toSortedMap(),
        orders = version.parts.filter { (part, stamp) -> stamp.order != join.version.parts.getValue(part).order }
            .mapValues { it.value.order },
        retired = version.retired.toSortedSet(),
        customName = source.customName,
        style = source.style,
        follow = source.autoFollowEnabled,
        places = source.places.takeUnless { it == shown.places },
        marks = version.places.takeUnless { it == join.version.places },
        walks = source.walks.takeUnless { it == shown.walks }?.map { it.id },
        line = if (includeLine) source.line() else null,
        lineRef = if (includeLine) null else digest
    )
}

private fun DriveVersion.lineDigest() = parts.getValue(HikePart.TRAIL).digest
