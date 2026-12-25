package app.openhikes.core.common.archive

/**
 * Where a file lies inside an archive that came from somebody else: a library backup, a shared
 * hike's zip, and the photo links and credits written inside them.
 *
 * The one check that keeps such a name inside the archive's own folder. Every name is read as it
 * stands: nothing is percent-decoded or Unicode-normalized, here or by a reader afterwards, so
 * `%2e%2e` and a full-width `．．` are odd names that lead nowhere, not steps up.
 *
 * A path from here is a place in the archive, never one on disk. The readers keep each file under a
 * name of their own in a folder of their own, so an entry that is a link, or whose name is longer
 * than a file's may be, writes nothing anywhere else either.
 */
internal object ArchivePath {
    private const val MAC_RESOURCE_FORK_DIRECTORY = "__MACOSX"
    private val URI_SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    /**
     * [path] as clean `/`-separated segments, or `null` for anything that could reach outside the
     * archive's own tree: a URI, an absolute path, or a `..` segment. `null` too for a path that
     * names nothing.
     */
    fun insideOrNull(path: String): String? {
        val trimmed = path.trim().replace('\\', '/')
        val segments = trimmed.split('/').filter { it.isNotEmpty() && it != "." }
        val isOutside = isUri(trimmed) || trimmed.startsWith("/") || segments.contains("..")
        return if (isOutside || segments.isEmpty()) null else segments.joinToString("/")
    }

    /**
     * Where the archive's entry [name] lies, or `null` for one to pass over: a path leaving the
     * archive, one of macOS's resource forks, or a hidden file.
     */
    fun ofEntryOrNull(name: String): String? = insideOrNull(name)?.takeUnless { path ->
        path.substringBefore('/') == MAC_RESOURCE_FORK_DIRECTORY || path.substringAfterLast('/').startsWith(".")
    }

    /** Whether [reference] starts with a scheme, as `https:` or `file:`, so it names no file of the archive. */
    fun isUri(reference: String): Boolean = URI_SCHEME.containsMatchIn(reference)
}
