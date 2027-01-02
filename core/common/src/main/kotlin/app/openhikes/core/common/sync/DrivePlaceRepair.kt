package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedPlace

/**
 * This join with every place put back that it lost although no hiker removed it.
 *
 * A restore over a deletion gives a place a new mark, and undoing that deletion can bring the old
 * mark back. Two versions can then hold the same place under different marks, each having seen the
 * other's. The merge takes both marks for removed. It has to stay that way: a reader of any build
 * merges the stored versions again and refuses a file that differs. So the place returns in a write
 * of its own on top of the join, which every build reads as an ordinary edit.
 *
 * A mark was removed only if a version has seen it and does not hold the place at all. The place
 * returns under its own marks, never a new one, so that a removal another phone made after seeing
 * them still wins. For the same reason the write counts as derived: a deletion that saw the join
 * stays. Writer, tick and contents depend on the join alone, so all phones and retries write the
 * same version.
 */
internal fun DriveHike.withPlacesNobodyRemoved(): DriveHike {
    val kept = hike?.places.orEmpty().mapTo(hashSetOf()) { it.id }
    val missing = version.branches.flatMap { it.places.orEmpty() }.mapTo(sortedSetOf()) { it.id } - kept
    // A clock that is full can take no more writers. Losing the place is better than no sync at all.
    return if (missing.isEmpty() || version.clock.size >= DriveHike.MAX_WRITERS) this else withReturning(missing)
}

private fun DriveHike.withReturning(missing: Set<String>): DriveHike {
    val writes = sources().sortedWith(
        compareByDescending<DriveHike> { it.version.parts.getValue(HikePart.PLACES).order }
            .thenByDescending { it.version.parts.getValue(HikePart.PLACES).digest }
    )
    val returned = missing.mapNotNull { id -> returning(id, writes) }
    if (returned.isEmpty()) return this
    val shown = checkNotNull(hike)
    val places = orderedPlaces(checkNotNull(writes.first().hike).places, shown.places + returned.map { it.first })
    val repaired = shown.copy(places = places)
    val line = version.parts.getValue(HikePart.TRAIL).digest
    val stamp = PartVersion(
        version.parts.getValue(HikePart.PLACES).order,
        repaired.fingerprints(line).getValue(HikePart.PLACES)
    )
    val next = version.withoutBranches().copy(
        clock = version.clock + (derivedWriter(version.fingerprint()) to 1L),
        parts = version.parts + (HikePart.PLACES to stamp),
        places = version.places + returned.associate { (place, mark) -> place.digest() to mark }
    )
    return copy(version = next, hike = repaired)
}

/** The place as the version that last changed its places shows it, with every mark nobody removed. */
private fun returning(id: String, writes: List<DriveHike>): Pair<ArchivedPlace, PlaceMark>? {
    val (holders, others) = writes.partition { write -> write.hike?.places.orEmpty().any { it.id == id } }
    val held = holders.map { write ->
        write to write.placeValues().values.filter { it.place.id == id }.flatMap { it.writes.entries }
            .filter { (writer, tick) -> others.none { (it.version.clock[writer] ?: 0L) >= tick } }
    }.filter { (_, marks) -> marks.isNotEmpty() }
    val (latest) = held.firstOrNull() ?: return null
    // A mark has one tick per writer. Whoever saw the later one has seen the earlier one too.
    val marks = held.flatMap { it.second }.groupBy({ it.key }, { it.value }).mapValues { it.value.max() }.toSortedMap()
    val place = checkNotNull(latest.hike).places.first { it.id == id }
    val writer = marks.firstKey()
    return place to PlaceMark(writer, marks.getValue(writer), marks - writer)
}
