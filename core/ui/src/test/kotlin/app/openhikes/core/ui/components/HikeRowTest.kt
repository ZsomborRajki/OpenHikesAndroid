package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HikeRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val loop = HikeSummary(
        id = HikeId("loop"),
        title = "Thumsee Loop",
        distanceMeters = 5_200.0,
        dateEpochMillis = 1_767_225_600_000L
    )
    private val ridge = HikeSummary(
        id = HikeId("ridge"),
        title = "Evening Alpine Crest",
        distanceMeters = 9_150.0,
        dateEpochMillis = 1_767_182_400_000L
    )
    private val loopSketch = requireNotNull(
        HikeLineSketch.fit(
            listOf(
                listOf(
                    GeoCoordinate(47.0, 12.0),
                    GeoCoordinate(47.0, 12.01),
                    GeoCoordinate(47.01, 12.01),
                    GeoCoordinate(47.0, 12.0)
                )
            )
        )
    )

    @Test
    fun aLandingLineRedrawsItsOwnTileWithoutRecomposingTheListOrChangingWhatTheRowSays() {
        val lineState = mutableStateOf(emptyMap<HikeId, HikeLineSketch>())
        val lines = HikeLineLookup<HikeId> { lineState.value[it] }
        var listCompositions = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SideEffect { listCompositions += 1 }
                Column {
                    for (hike in listOf(loop, ridge)) {
                        HikeRow(
                            hike = hike,
                            distanceUnit = DistanceUnit.METRIC,
                            isSelected = false,
                            onClick = {},
                            onDeleteClick = {},
                            lines = lines
                        )
                    }
                }
            }
        }
        lineAt(loop).assertDoesNotExist()
        val spokenBefore = spokenRow(loop)

        lineState.value = mapOf(loop.id to loopSketch)
        composeRule.waitForIdle()

        lineAt(loop).assertExists()
        lineAt(ridge).assertDoesNotExist()
        assertThat(listCompositions).isEqualTo(1)
        assertThat(spokenRow(loop)).isEqualTo(spokenBefore)
        assertThat(spokenBefore).hasSize(2)
        assertThat(spokenBefore.first()).isEqualTo("Thumsee Loop")
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(loop.id.value)).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun aRowWithNoLookupLeadsWithItsStandInIcon() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeRow(
                    hike = loop,
                    distanceUnit = DistanceUnit.METRIC,
                    isSelected = false,
                    isRecording = true,
                    onClick = {},
                    onDeleteClick = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(loop.id.value)).assertExists()
        lineAt(loop).assertDoesNotExist()
    }

    private fun lineAt(hike: HikeSummary) =
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowLine(hike.id.value), useUnmergedTree = true)

    private fun spokenRow(hike: HikeSummary): List<String> = composeRule
        .onNodeWithTag(OpenHikesTestTags.hikeRow(hike.id.value))
        .fetchSemanticsNode()
        .config
        .getOrNull(SemanticsProperties.Text)
        .orEmpty()
        .map { it.text }
}
