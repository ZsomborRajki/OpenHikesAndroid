package app.openhikes.core.testing.android

import androidx.core.content.FileProvider
import org.junit.rules.ExternalResource

/**
 * Makes `FileProvider` look up the folders it serves afresh for each Robolectric test.
 *
 * `FileProvider` keeps the folders it found for each authority in a static map for the life of
 * the process, while Robolectric gives every test an app data folder of its own. Once one test has
 * asked for a URI, any later test in the same process is refused one for a file in its own cache.
 */
class FileProviderRootsRule : ExternalResource() {
    override fun before() = forgetRoots()

    override fun after() = forgetRoots()

    private fun forgetRoots() {
        val field = FileProvider::class.java.getDeclaredField(ROOTS_CACHE_FIELD).apply { isAccessible = true }
        val roots = field.get(null) as MutableMap<*, *>
        synchronized(roots) { roots.clear() }
    }

    private companion object {
        const val ROOTS_CACHE_FIELD = "sCache"
    }
}
