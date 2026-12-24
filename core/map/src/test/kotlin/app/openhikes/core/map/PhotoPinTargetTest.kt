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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.PhotoMapPin
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PhotoPinTargetTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun photoPinCutByChromeOrSheetIsOfferedOnlyWhenItsFullTargetIsVisible() {
        val item = photoPin()
        var pinTop by mutableStateOf(120.dp)
        var sheetTop by mutableStateOf(157.dp)
        var taps = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val targets = remember { MapMarkerTargets() }
                val density = LocalDensity.current
                TrackSheetTop(targets) { with(density) { sheetTop.toPx() } }
                Box(modifier = Modifier.size(300.dp)) {
                    PhotoPinTarget(
                        item = item,
                        isSelected = false,
                        targets = targets,
                        stackIndex = 0,
                        usablePadding = PaddingValues(top = 56.dp),
                        onClick = { taps += 1 },
                        modifier = Modifier.offset { IntOffset(120.dp.roundToPx(), pinTop.roundToPx()) }
                    )
                }
            }
        }

        val pin = composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_PIN, useUnmergedTree = true)
        pin.assertHasNoClickAction()
        pin.performTouchInput { click() }
        composeRule.runOnIdle { assertThat(taps).isEqualTo(1) }

        sheetTop = 180.dp
        pin.assertHasClickAction().assertContentDescriptionEquals(item.spokenLabel)

        pinTop = 50.dp
        pin.assertHasNoClickAction()
    }

    @Test
    fun scaleBarOverlappingThePinRemovesItsActionUntilTheBarMovesOrDisappears() {
        val item = photoPin()
        var barLeft by mutableStateOf(110.dp)
        var showBar by mutableStateOf(true)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val targets = remember { MapMarkerTargets() }
                TrackSheetTop(targets, NoSheetTop)
                Box(modifier = Modifier.size(300.dp).mapMarkerHost()) {
                    PhotoPinTarget(
                        item = item,
                        isSelected = false,
                        targets = targets,
                        stackIndex = 0,
                        usablePadding = PaddingValues(),
                        onClick = {},
                        modifier = Modifier.offset(x = 120.dp, y = 120.dp)
                    )
                    if (showBar) {
                        Box(
                            modifier = Modifier
                                .offset { IntOffset(barLeft.roundToPx(), 150.dp.roundToPx()) }
                                .size(width = 96.dp, height = 30.dp)
                                .mapMarkerObstruction()
                        )
                    }
                }
            }
        }

        val pin = composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_PIN, useUnmergedTree = true)
        pin.assertHasNoClickAction()
        barLeft = 168.dp
        pin.assertHasClickAction()
        barLeft = 110.dp
        pin.assertHasNoClickAction()
        showBar = false
        pin.assertHasClickAction().assertContentDescriptionEquals(item.spokenLabel)
    }

    /** TalkBack reads the state and what a double tap does, so a hiker who cannot see the photo can close it. */
    @Test
    fun thePinOfAnOpenPhotoIsSelectedAndSaysItsTapClosesThePhoto() {
        val item = photoPin()
        var isSelected by mutableStateOf(false)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val targets = remember { MapMarkerTargets() }
                TrackSheetTop(targets, NoSheetTop)
                Box(modifier = Modifier.size(300.dp)) {
                    PhotoPinTarget(
                        item = item,
                        isSelected = isSelected,
                        targets = targets,
                        stackIndex = 0,
                        usablePadding = PaddingValues(),
                        onClick = { isSelected = !isSelected },
                        modifier = Modifier.offset(x = 120.dp, y = 120.dp)
                    )
                }
            }
        }

        val pin = composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_PIN, useUnmergedTree = true)
        pin.assertIsNotSelected().assert(hasClickLabel(null))
        pin.performSemanticsAction(SemanticsActions.OnClick)
        pin.assertIsSelected().assert(hasClickLabel("Close photo"))
        pin.performSemanticsAction(SemanticsActions.OnClick)
        pin.assertIsNotSelected().assert(hasClickLabel(null))
    }

    private fun hasClickLabel(label: String?) = SemanticsMatcher("click action is labeled $label") { node ->
        node.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    private fun photoPin(): MapPhotoPinItem {
        val photo = HikePhoto(
            id = "photo",
            hikeId = HikeId("hike"),
            capturedAtEpochMillis = 0L,
            coordinate = GeoCoordinate(47.72, 12.82)
        )
        return MapPhotoPinItem(
            pin = PhotoMapPin.pinsFor(listOf(photo)).single(),
            tintHex = "#2E7D32",
            spokenLabel = "Photo taken here"
        )
    }
}
