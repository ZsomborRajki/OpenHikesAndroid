package app.openhikes.wear.ui

import app.openhikes.core.model.WatchFollowPosition

/** The hiker on a trail's map, read as it is drawn so that a fix or a turn of the wrist only redraws. */
internal class TrailMapHiker(
    val position: () -> WatchFollowPosition?,
    val heading: () -> Double? = { null },
    /** The last fix is too old to say where the hiker is now. */
    val isStale: () -> Boolean = { false }
)
