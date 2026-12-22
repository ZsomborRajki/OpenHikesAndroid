package app.openhikes.core.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.PhotoMapPin
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrailPhotoPinsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var overlay by mutableStateOf(MapTrailPhotosOverlay())

    /** TalkBack's focus and a finger already down stay with the node, so the node has to stay with its photo. */
    @Test
    fun aPinStaysTheSameNodeWhenAnEarlierPhotoGetsAPinBeforeIt() {
        val first = photo(id = "first", longitude = 12.80)
        val second = photo(id = "second", longitude = 12.81)
        show(second)
        setPins()
        val node = composeRule.onNodeWithContentDescription("second").fetchSemanticsNode().id

        show(first, second)

        assertThat(composeRule.onNodeWithContentDescription("second").fetchSemanticsNode().id).isEqualTo(node)
    }

    @Test
    fun aPinStaysTheSameNodeWhenAnEarlierPhotoJoinsItAtItsSpot() {
        val first = photo(id = "first", longitude = 12.81)
        val second = photo(id = "second", longitude = 12.81)
        show(second)
        setPins()
        val node = composeRule.onNodeWithContentDescription("second").fetchSemanticsNode().id

        show(first, second)

        assertThat(composeRule.onNodeWithContentDescription("first").fetchSemanticsNode().id).isEqualTo(node)
    }

    private fun show(vararg photos: HikePhoto) {
        val pins = PhotoMapPin.pinsFor(photos.toList()).map { pin ->
            MapPhotoPinItem(pin = pin, tintHex = "#2E7D32", spokenLabel = pin.photo.id)
        }
        overlay = MapTrailPhotosOverlay(pins = pins)
    }

    private fun setPins() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val targets = remember { MapMarkerTargets() }
                TrackSheetTop(targets, NoSheetTop)
                Box(modifier = Modifier.size(300.dp)) {
                    TrailPhotoPins(
                        overlay = overlay,
                        targets = targets,
                        usablePadding = PaddingValues(),
                        onTapPin = {},
                        placement = { coordinate ->
                            Modifier.offset(x = ((coordinate.longitude - WEST_LONGITUDE) * DP_PER_DEGREE).dp)
                        }
                    )
                }
            }
        }
    }

    private fun photo(id: String, longitude: Double) = HikePhoto(
        id = id,
        hikeId = HikeId("hike"),
        capturedAtEpochMillis = 0L,
        coordinate = GeoCoordinate(47.72, longitude)
    )

    private companion object {
        const val WEST_LONGITUDE = 12.80
        const val DP_PER_DEGREE = 10_000.0
    }
}
