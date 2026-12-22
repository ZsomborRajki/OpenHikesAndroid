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
     * description of another plugin, does not count as listed. A list this cannot read fails the test.
     */
    private fun listedIds(): List<String> {
        val lines = File("../../AGENTS.md").readLines()
        val heading = lines.indexOfFirst { LIST_HEADING in it }
        check(heading >= 0) { "AGENTS.md has no line with \"$LIST_HEADING\"" }
        val bullets = lines.drop(heading + 1)
            .takeWhile { it.isBlank() || it.startsWith(LIST_INDENT) }
            .filter { BULLET.containsMatchIn(it) }
        check(bullets.isNotEmpty()) { "AGENTS.md has no bullets under \"$LIST_HEADING\"" }
        return bullets.flatMap { bullet ->
            val ids = checkNotNull(LEADING_IDS.find(bullet)) { "This bullet does not start with a plugin id: $bullet" }
            QUOTED.findAll(ids.value).map { it.groupValues[1] }
        }
    }

    /** The ids of the plugin descriptors Gradle generates from `gradlePlugin { plugins { … } }`. */
    private fun registeredIds(): List<String> = javaClass.classLoader.getResources("META-INF/gradle-plugins").toList()
        .filter { it.protocol == "file" }
        .flatMap { File(it.toURI()).listFiles().orEmpty().toList() }
        .filter { it.extension == "properties" }
        .map { it.nameWithoutExtension }

    private companion object {
        const val LIST_HEADING = "**`build-logic/` composite build** convention plugins:"
        const val LIST_INDENT = "    "
        val BULLET = Regex("""^\s*[-*+]\s""")
        val LEADING_IDS = Regex("""^\s*[-*+]\s+`[^`]+`(?:\s*/\s*`[^`]+`)*""")
        val QUOTED = Regex("`([^`]+)`")
    }
}
