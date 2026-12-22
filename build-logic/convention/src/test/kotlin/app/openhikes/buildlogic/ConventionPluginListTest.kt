package app.openhikes.buildlogic

import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/** Keeps the convention plugins `AGENTS.md` lists the same as the ones this build registers. */
class ConventionPluginListTest {
    @Test
    fun `AGENTS lists every registered convention plugin and no other`() {
        assertWithMessage("convention plugin ids listed in AGENTS.md, against those build-logic registers")
            .that(listedIds())
            .containsExactlyElementsIn(registeredIds())
    }

    /**
     * The ids each bullet under the list's heading starts with. An id named later in a bullet, in the
     * description of another plugin, does not count as listed.
     */
    private fun listedIds(): List<String> = File("../../AGENTS.md").readLines()
        .dropWhile { LIST_HEADING !in it }
        .drop(1)
        .takeWhile { it.startsWith(LIST_INDENT) }
        .mapNotNull { LEADING_IDS.find(it)?.value }
        .flatMap { ids -> QUOTED.findAll(ids).map { it.groupValues[1] } }

    /** The ids of the plugin descriptors Gradle generates from `gradlePlugin { plugins { … } }`. */
    private fun registeredIds(): List<String> = javaClass.classLoader.getResources("META-INF/gradle-plugins").toList()
        .filter { it.protocol == "file" }
        .flatMap { File(it.toURI()).listFiles().orEmpty().toList() }
        .filter { it.extension == "properties" }
        .map { it.nameWithoutExtension }

    private companion object {
        const val LIST_HEADING = "**`build-logic/` composite build** convention plugins:"
        const val LIST_INDENT = "    "
        val LEADING_IDS = Regex("""^ {4}- `[^`]+`(?: / `[^`]+`)*""")
        val QUOTED = Regex("`([^`]+)`")
    }
}
