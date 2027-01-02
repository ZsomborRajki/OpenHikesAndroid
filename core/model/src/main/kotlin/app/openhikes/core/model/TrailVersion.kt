package app.openhikes.core.model

/**
 * What a copy of a hike's trail kept elsewhere, as on a watch, is made from, cheap enough to compare
 * for a whole library: two of one hike differ when its name or its line changed, and not when its
 * heights, photos, places, walks or look did.
 *
 * [lineRevision] is the one the hike's last route edit recorded ([RouteEdit.lineRevision]), `null` for a
 * line never edited or reverted to the original. It tells apart lines of one length, such as a hike and
 * the same hike reversed.
 */
data class TrailVersion(val title: String, val lengthMeters: Double, val pointCount: Int, val lineRevision: String?)
