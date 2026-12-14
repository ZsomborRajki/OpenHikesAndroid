package app.openhikes.core.model

/**
 * One launcher shortcut to a hike the hiker opened lately, opening it through the read-only
 * [TrailWidgetDeepLink.hikeUri] link.
 */
data class RecentHikeShortcut(val hikeId: HikeId, val label: String) {
    val shortcutId: String
        get() = RecentHikeShortcuts.shortcutId(hikeId)

    val deepLinkUri: String
        get() = TrailWidgetDeepLink.hikeUri(hikeId)
}

/**
 * Which recently opened hikes the launcher offers beside the static *Record a hike* and *Make a
 * trail* shortcuts.
 *
 * Most launchers show four shortcuts, and the two static ones come first, so [MAX_RECENT_HIKES]
 * keeps the newest two hikes in view rather than publishing more than anyone sees. A hike being
 * recorded is not offered (the recording has its own shortcut), and a hike deleted from the library
 * disappears from the list on the next reconciliation.
 */
object RecentHikeShortcuts {
    const val MAX_RECENT_HIKES = 2
    private const val ID_PREFIX = "hike/"

    fun shortcutId(hikeId: HikeId): String = ID_PREFIX + hikeId.value

    /** The hike a recent-hike shortcut opens, or null for the static and any foreign shortcut. */
    fun hikeIdOf(shortcutId: String): HikeId? = shortcutId
        .takeIf { it.startsWith(ID_PREFIX) }
        ?.removePrefix(ID_PREFIX)
        ?.takeIf { it.isNotEmpty() }
        ?.let(::HikeId)

    /** [recent] (newest first) once [opened] has been opened: moved to the front, capped. */
    fun afterOpening(recent: List<HikeId>, opened: HikeId, max: Int = MAX_RECENT_HIKES): List<HikeId> =
        (listOf(opened) + recent.filterNot { it == opened }).take(max)

    /**
     * The shortcuts to publish for [recent] (newest first) against the current [library]: hikes
     * no longer in the library or still being recorded are dropped, and each label follows the
     * hike's current title, falling back to [fallbackLabel] because a launcher refuses an empty one.
     */
    fun resolve(
        recent: List<HikeId>,
        library: List<HikeSummary>,
        fallbackLabel: String,
        max: Int = MAX_RECENT_HIKES
    ): List<RecentHikeShortcut> {
        val byId = library.associateBy { it.id }
        return recent
            .distinct()
            .mapNotNull { id -> byId[id]?.takeUnless { it.isRecording } }
            .take(max)
            .map { summary -> RecentHikeShortcut(summary.id, summary.displayTitle.ifBlank { fallbackLabel }) }
    }
}
