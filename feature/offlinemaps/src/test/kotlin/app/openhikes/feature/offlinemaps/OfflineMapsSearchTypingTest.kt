package app.openhikes.feature.offlinemaps

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.OfflineCountrySort
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The page answers a key press only once its whole list is built, and typing is faster than that. */
@RunWith(RobolectricTestRunner::class)
class OfflineMapsSearchTypingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aCountryTypedFasterThanThePageAnswersKeepsEveryLetter() {
        val queries = mutableListOf<String>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                OfflineMapsSearchAndSortBar(
                    searchQuery = "",
                    sort = OfflineCountrySort.NAME,
                    availableSorts = listOf(OfflineCountrySort.NAME),
                    onSearchQueryChange = { queries += it },
                    onClearSearch = {},
                    onSearchFocusChanged = {},
                    onSortChange = {}
                )
            }
        }

        val field = composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_SEARCH)
        "liechtenstein".forEach { letter -> field.performTextInput(letter.toString()) }

        field.assertTextContains("liechtenstein")
        assertThat(queries.last()).isEqualTo("liechtenstein")
    }
}
