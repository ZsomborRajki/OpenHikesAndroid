package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.ArchivedRouteStyle

/**
 * [hike], restored from a backup over the [deletion] it undoes, beside a [live] version that another
 * phone published without seeing that restore.
 *
 * A backup does not say when its values were chosen. Stamped like new edits, they could undo a
 * rename or a trim that brought the hike back on the other phone. So a value that only one side
 * has set wins, on either side, and walks and places of both stay. Null if both sides set the same
 * thing differently, or if the stamps of [live] leave no room for the right one to win. Nothing may
 * be published then.
 */
fun restoredBeside(hike: ArchivedHike, deletion: DriveVersion, live: DriveHike, writer: String): DriveHike? {
    val theirs = live.version.parts
    val wins = live.hike?.takeIf { hike.agreesOnPlaces(it) }?.let { hike.winsOver(it, theirs) } ?: return null
    // A logical order is the sum of a clock, so outranking a later stamp takes a later tick.
    val outranked = wins.maxOfOrNull { theirs.getValue(it).order } ?: 0L
    val skipped = outranked - deletion.clock.values.sum()
    val base = if (skipped <= 0L) {
        deletion
    } else {
        deletion.copy(clock = deletion.clock + (writer to (deletion.clock[writer] ?: 0L) + skipped))
    }
    val record = DriveHike.changed(hike.id, hike, base, writer)
    val parts = record.version.parts.mapValues { (part, stamp) ->
        if (part in wins) stamp else stamp.copy(order = LOWEST)
    }
    return record.copy(version = record.version.copy(parts = parts))
}

private fun ArchivedHike.agreesOnPlaces(live: ArchivedHike): Boolean {
    val theirs = live.places.associateBy { it.id }
    return places.all { place -> theirs[place.id].let { it == null || it == place } }
}

/** The parts to take from this restored copy. Null if any part has no clear answer. */
private fun ArchivedHike.winsOver(live: ArchivedHike, stamps: Map<HikePart, PartVersion>): Set<HikePart>? {
    // Merging joins places and walks by ID, whatever their order.
    val differing = fingerprints().filter { (part, digest) ->
        digest != stamps.getValue(part).digest && part != HikePart.PLACES && part != HikePart.WALKS
    }
    val choices = differing.mapValues { (part, digest) ->
        val stamp = stamps.getValue(part)
        val choice = choose(part, live)
        val loses = stamp.order <= LOWEST && stamp.digest < digest
        if (choice == Choice.LIVE && loses) Choice.UNCLEAR else choice
    }
    return choices.filterValues { it == Choice.RESTORED }.keys.takeIf { Choice.UNCLEAR !in choices.values }
}

private const val LOWEST = 1L

private enum class Choice { RESTORED, LIVE, EITHER, UNCLEAR }

private fun ArchivedHike.choose(part: HikePart, live: ArchivedHike): Choice = when (part) {
    HikePart.NAME -> onlySet(customName != null, live.customName != null)
    HikePart.STYLE -> onlySet(style != ArchivedRouteStyle(), live.style != ArchivedRouteStyle())
    HikePart.FOLLOW -> onlySet(!autoFollowEnabled, !live.autoFollowEnabled)
    else -> when {
        bare().line() == live.bare().line() -> Choice.EITHER
        live.isRouteEditOf(this) -> Choice.LIVE
        isRouteEditOf(live) -> Choice.RESTORED
        else -> Choice.UNCLEAR
    }
}

private fun onlySet(restored: Boolean, live: Boolean) = when {
    restored && live -> Choice.UNCLEAR
    restored -> Choice.RESTORED
    else -> Choice.LIVE
}

// Opening a hike can have filled the heights of one copy before or after its route was edited.
private fun ArchivedHike.isRouteEditOf(whole: ArchivedHike) =
    originalRoute.isNotEmpty() && originalRoute.withoutHeights() == whole.route.withoutHeights()

private fun List<ArchivedRoutePoint>.withoutHeights() = map { it.copy(elevationMeters = null) }
