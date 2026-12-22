package app.openhikes.shell

import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The query comes back through the home state, and typing is faster than that. */
@RunWith(RobolectricTestRunner::class)
class DockedSearchTypingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aSearchTypedFasterThanTheQueryComesBackKeepsEveryLetter() {
        val queries = mutableListOf<String>()
        val focusRequester = FocusRequester()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                DockedSearchField(
                    searchQuery = "",
                    onSearchQueryChange = { queries += it },
                    onClearSearch = {},
                    onSubmitSearch = {},
                    onSearchFocusChanged = {},
                    onOpenSettings = {},
                    searchFocusRequester = focusRequester
                )
            }
        }

        val field = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH)
        "thumsee".forEach { letter -> field.performTextInput(letter.toString()) }

        field.assertTextContains("thumsee")
        assertThat(queries.last()).isEqualTo("thumsee")
    }
}
