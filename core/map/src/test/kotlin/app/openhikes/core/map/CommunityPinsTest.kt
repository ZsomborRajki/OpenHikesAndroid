package app.openhikes.core.map

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityPinsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val west = GeoCoordinate(47.0, 12.0)
    private val east = GeoCoordinate(47.0, 13.0)
    private val trail = MapCommunityPinItem("trail", "Trail", east, "#2E7D32", false, "Trail")
    private val photo = MapCommonsPhotoPinItem("first", west, null, 1, "First")
    private var overlay by mutableStateOf(MapCommunityOverlay())
    private var sheetTop by mutableStateOf(200.dp)
    private var pinTop by mutableStateOf(110.dp)
    private var now = 1_000L
    private val order = MapTapOrder { now }

    @Test
    fun removingTheFirstPhotoGroupKeepsTheSecondPictureWithoutReloadingIt() {
        val first = photo.copy(coverFilePath = picture(Color.Red))
        val second = MapCommonsPhotoPinItem("second", east, picture(Color.Blue), 2, "Second")
        overlay = MapCommunityOverlay(areaPhotoGroups = listOf(first, second))
        show()
        composeRule.waitUntil { centerColor("First") == Color.Red && centerColor("Second") == Color.Blue }
        val node = composeRule.onNodeWithContentDescription("Second").fetchSemanticsNode().id

        folder.delete()
        overlay = overlay.copy(areaPhotoGroups = listOf(second))

        assertThat(composeRule.onNodeWithContentDescription("Second").fetchSemanticsNode().id).isEqualTo(node)
        assertThat(centerColor("Second")).isEqualTo(Color.Blue)
    }

    @Test
    fun bothTargetsMustClearTheSheetAndTheTopInset() {
        overlay = MapCommunityOverlay(pins = listOf(trail), areaPhotoGroups = listOf(photo))
        sheetTop = 140.dp
        show()
        val pin = composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_HIKE_PIN, useUnmergedTree = true)
        val picture = composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_COMMONS_PHOTO_PIN, useUnmergedTree = true)
        pin.assertHasNoClickAction()
        picture.assertHasNoClickAction()

        sheetTop = 180.dp
        pin.assertHasClickAction()
        picture.assertHasClickAction()

        pin.performSemanticsAction(SemanticsActions.OnClick)
        assertThat(order.isOvertaken(999L)).isTrue()
        now = 2_000L
        picture.performSemanticsAction(SemanticsActions.OnClick)
        assertThat(order.isOvertaken(1_999L)).isTrue()

        pinTop = 42.dp
        pin.assertHasNoClickAction()
        picture.assertHasNoClickAction()
    }

    @Test
    fun aDelayedTouchDoesNotOvertakeALaterMapTap() {
        now = Long.MAX_VALUE
        overlay = MapCommunityOverlay(pins = listOf(trail))
        show()
        composeRule.onNodeWithContentDescription("Trail").performTouchInput { click() }
        assertThat(order.isOvertaken(0L)).isTrue()
        assertThat(order.isOvertaken(Long.MAX_VALUE - 1)).isFalse()
    }

    private fun show() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalMapTapOrder provides order) {
                    Box(modifier = Modifier.size(300.dp).observeMarkerTouches(order)) {
                        CommunityPins(
                            overlay,
                            interactionHandlerProvider = { null },
                            usablePadding = PaddingValues(top = 56.dp),
                            sheetTopProvider = { with(density) { sheetTop.toPx() } }
                        ) { spot ->
                            Modifier.offset(x = if (spot == west) 20.dp else 120.dp, y = pinTop)
                        }
                    }
                }
            }
        }
    }

    private fun centerColor(label: String): Color {
        val pixels = composeRule.onNodeWithContentDescription(label).captureToImage().toPixelMap()
        return pixels[pixels.width / 2, pixels.height / 2]
    }

    private fun picture(color: Color): String {
        val file = folder.newFile()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color.toArgb())
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file.path
    }
}
