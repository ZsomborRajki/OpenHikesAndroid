package app.openhikes.core.common.community

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CuratedTrailTagsTest {
    @Test
    fun aListOfWebsitesIsItsFirstPage() {
        assertThat(websiteOf("https://trail.example/411;https://alpenverein.example"))
            .isEqualTo("https://trail.example/411")
    }

    @Test
    fun aWebsiteThatNamesNoWebPageIsLeftOut() {
        assertThat(websiteOf("javascript:alert(1)")).isNull()
        assertThat(websiteOf("trail.example")).isNull()
    }

    private fun websiteOf(tag: String): String? = CuratedTrailTags.facts(mapOf("website" to tag)).websiteUrl
}
