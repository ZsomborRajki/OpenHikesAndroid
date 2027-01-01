package app.openhikes.feature.walks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.PhotoShareRepository
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The share card of a hike with no title of its own, on a phone in German: the editor and the
 * shared picture both print the German word for a hike, and TalkBack says it. What is printed is
 * compared with the card of a hike really called that.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w411dp-h891dp")
class WalkShareUntitledHikeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val photo = createBitmap(400, 300, Bitmap.Config.ARGB_8888)
    private lateinit var editor: View
    private var title by mutableStateOf("")

    @Test
    fun theEditorNamesAnUntitledHikeInThePhonesLanguageAndKeepsATitleItHas() {
        composeRule.setContent {
            editor = LocalView.current
            OpenHikesTheme(dynamicColor = false) {
                WalkShareScreen(
                    uiState = cardOf(title),
                    loadThumbnailBytes = { null },
                    onPickFromLibrary = {},
                    onAction = {},
                    onClose = {},
                    zoneId = ZoneId.of("UTC")
                )
            }
        }

        val untitled = figuresBox("")

        assertThat(untitled.sameAs(figuresBox("Wanderung"))).isTrue()
        assertThat(untitled.sameAs(figuresBox("Hike"))).isFalse()
        title = ""
        composeRule.onNodeWithTag(FIGURES_BOX).assertContentDescriptionContains("Wanderung,", substring = true)
        title = "Ridge Loop"
        composeRule.onNodeWithTag(FIGURES_BOX).assertContentDescriptionContains("Ridge Loop,", substring = true)
    }

    @Test
    fun theSharedPictureNamesAnUntitledHikeInThePhonesLanguageAndItsFileKeepsItsStoredName() = runTest {
        val untitled = export("")

        assertThat(untitled.bytes).isEqualTo(export("Wanderung").bytes)
        assertThat(untitled.bytes).isNotEqualTo(export("Hike").bytes)
        assertThat(untitled.fileName).startsWith("Hike-")
    }

    private fun figuresBox(hikeTitle: String): Bitmap {
        title = hikeTitle
        composeRule.waitForIdle()
        // Robolectric's window capture can return just the window background on the first frame.
        // Draw the editor itself into a bitmap clipped to the same figures box.
        val box = composeRule.onNodeWithTag(FIGURES_BOX).fetchSemanticsNode()
        return composeRule.runOnIdle {
            val bitmap = createBitmap(box.size.width, box.size.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.translate(-box.positionInRoot.x, -box.positionInRoot.y)
            editor.draw(canvas)
            bitmap
        }
    }

    private suspend fun TestScope.export(hikeTitle: String): SharedFile {
        val shared = mutableListOf<SharedFile>()
        val exporter = DefaultWalkShareCardExporter(
            context = ApplicationProvider.getApplicationContext<Context>(),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            photoShareRepository = CapturingShareRepository(shared)
        )
        val card = cardOf(hikeTitle)
        val request = WalkShareExportRequest(
            photo = photo,
            figures = checkNotNull(card.figures),
            shape = card.shape,
            tintColorArgb = TINT_ARGB,
            layout = card.layout,
            photoFrame = WalkSharePhotoFrame(),
            distanceUnit = DistanceUnit.METRIC
        )
        assertThat(exporter.export(request).isSuccess).isTrue()
        return shared.single()
    }

    private fun cardOf(hikeTitle: String) = WalkShareUiState(
        hikeId = HikeId("h1"),
        walkId = "w1",
        isRouteReady = true,
        picture = photo.asImageBitmap(),
        pictureSize = WalkShareSize(400.0, 300.0),
        pictureSource = WalkSharePictureSource.Library,
        figures = WalkShareFigures(
            title = hikeTitle,
            coveredMeters = 2_710.0,
            walkedMeters = 2_710.0,
            activeSeconds = 2_700.0,
            ascentMeters = null,
            descentMeters = null,
            completion = 0.5,
            startedAtEpochMillis = 1_750_000_000_000L
        ),
        shape = WalkShareRouteShape.Empty,
        layout = WalkShareLayout.Standard
    )

    private class SharedFile(val fileName: String, val bytes: ByteArray)

    private class CapturingShareRepository(private val shared: MutableList<SharedFile>) : PhotoShareRepository {
        override suspend fun prepareCommonsPhoto(photo: CommonsTrailPhoto): Result<PreparedSharePhoto> =
            error("A share card is no Commons photo")

        override fun creditText(credit: CommonsPhotoCredit): String? = null

        override suspend fun prepareImage(
            fileName: String,
            mimeType: String,
            bytes: ByteArray
        ): Result<PreparedSharePhoto> {
            shared += SharedFile(fileName, bytes)
            return Result.success(PreparedSharePhoto(File(fileName), fileName, mimeType))
        }
    }

    private companion object {
        val FIGURES_BOX = OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue)
        const val TINT_ARGB = 0xFF2E7D32.toInt()
    }
}
