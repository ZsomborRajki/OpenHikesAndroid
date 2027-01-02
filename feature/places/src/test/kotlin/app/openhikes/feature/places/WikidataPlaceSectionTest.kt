package app.openhikes.feature.places

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.intl.LocaleList
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.WikidataPlace
import app.openhikes.core.model.WikipediaArticle
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WikidataPlaceSectionTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun anArticleIsReadWithTheVoiceOfItsOwnLanguage() {
        val article = WikipediaArticle(
            title = "Hütte",
            extract = "Eine Hütte am Weg.",
            url = "https://de.wikipedia.org/wiki/H%C3%BCtte",
            language = "de"
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WikidataPlaceSection(
                    place = WikidataPlace(item = "Q1", article = article, photo = null),
                    onOpenUrl = {}
                )
            }
        }

        val text = composeRule.onNodeWithTag(OpenHikesTestTags.WIKIDATA_PLACE_EXTRACT)
            .fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertThat(text.text).isEqualTo(article.extract)
        assertThat(text.spanStyles.single().item.localeList).isEqualTo(LocaleList("de"))
    }
}
