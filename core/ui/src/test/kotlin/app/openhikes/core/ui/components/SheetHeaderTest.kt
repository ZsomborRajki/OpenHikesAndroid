package app.openhikes.core.ui.components

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Native graphics measures real glyphs, so a title wraps where it would on a phone.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp")
class SheetHeaderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var hostView: View

    @Test
    fun closeHeaderPutsTheTitleFirstAndTheCloseButtonAtTheTrailingEdge() {
        var closes = 0
        setHeader(navigation = SheetHeaderNavigation.CLOSE, onNavigate = { closes += 1 })

        val title = bounds(TITLE_TAG)
        val action = bounds(ACTION_TAG)
        val close = bounds(NAVIGATION_TAG)

        assertThat(title.left).isLessThan(action.left)
        assertThat(action.right).isAtMost(close.left)
        assertThat(close.right).isAtMost(HEADER_WIDTH)
        composeRule.onNodeWithTag(NAVIGATION_TAG).assertContentDescriptionEquals("Close").performClick()
        assertThat(closes).isEqualTo(1)
    }

    @Test
    fun backHeaderPutsTheArrowBeforeTheTitleAndActionsAfterIt() {
        var backs = 0
        setHeader(navigation = SheetHeaderNavigation.BACK, onNavigate = { backs += 1 })

        val back = bounds(NAVIGATION_TAG)
        val title = bounds(TITLE_TAG)
        val action = bounds(ACTION_TAG)

        assertThat(back.right).isAtMost(title.left)
        assertThat(title.right).isAtMost(action.left)
        composeRule.onNodeWithTag(NAVIGATION_TAG).assertContentDescriptionEquals("Back").performClick()
        assertThat(backs).isEqualTo(1)
    }

    @Test
    fun closeButtonKeepsAFullTouchTarget() {
        setHeader(navigation = SheetHeaderNavigation.CLOSE)

        assertFullTouchTarget(bounds(NAVIGATION_TAG))
    }

    @Test
    fun backButtonKeepsAFullTouchTarget() {
        setHeader(navigation = SheetHeaderNavigation.BACK)

        assertFullTouchTarget(bounds(NAVIGATION_TAG))
    }

    @Test
    fun titleThatOverflowsOneLineTakesASecondLineBesideTheActions() {
        setHeader(navigation = SheetHeaderNavigation.CLOSE, title = TWO_LINE_TITLE)

        assertThat(wholeTitleLines()).isEqualTo(2)
        val title = bounds(TITLE_TAG)
        val action = bounds(ACTION_TAG)
        assertThat(action.left).isAtLeast(title.right)
        assertThat(action.top).isLessThan(title.bottom)
        assertThat(bounds(NAVIGATION_TAG).left).isAtLeast(action.right)
    }

    @Test
    fun titleThatNeedsMoreThanTwoLinesMovesTheActionsUnderItAndKeepsCloseOnTheFirstLine() {
        setHeader(navigation = SheetHeaderNavigation.CLOSE, title = LONG_TITLE)

        composeRule.onNodeWithTag(TITLE_TAG)
            .assertIsDisplayed()
            .assert(SemanticsMatcher("is a heading") { it.config.getOrNull(SemanticsProperties.Heading) != null })
        assertThat(wholeTitleLines()).isAtLeast(2)
        assertActionsUnderTitle()
        val close = bounds(NAVIGATION_TAG)
        assertThat(close.right).isEqualTo(HEADER_WIDTH - HEADER_END_PADDING)
        assertCenteredOnTheTitlesFirstLine(close)
        assertFullTouchTarget(close)
    }

    @Test
    fun titleWithNoActionsWrapsBesideCloseWhichStaysOnItsFirstLine() {
        setContent {
            SheetHeader(
                title = LONG_TITLE,
                navigation = SheetHeaderNavigation.CLOSE,
                onNavigate = {},
                navigationTestTag = NAVIGATION_TAG,
                titleTestTag = TITLE_TAG
            )
        }

        assertThat(wholeTitleLines()).isAtLeast(2)
        val title = bounds(TITLE_TAG)
        val close = bounds(NAVIGATION_TAG)
        assertThat(close.left).isAtLeast(title.right)
        assertCenteredOnTheTitlesFirstLine(close)
        assertFullTouchTarget(close)
    }

    @Test
    fun wordTooWideForTheRoomBesideTheActionsMovesThemUnderTheTitle() {
        setHeader(navigation = SheetHeaderNavigation.CLOSE, title = "Rauschbergbahnrundweg", actionLabel = "Start Hike")

        assertThat(wholeTitleLines()).isEqualTo(1)
        assertActionsUnderTitle()
    }

    @Test
    fun largeTextMovesTheActionsUnderATitleThatWouldOtherwiseTakeTwoLinesBesideThem() {
        setHeader(navigation = SheetHeaderNavigation.CLOSE, title = "Thumsee Loop", fontScale = LARGE_FONT_SCALE)

        assertThat(wholeTitleLines()).isEqualTo(1)
        assertActionsUnderTitle()
        assertFullTouchTarget(bounds(NAVIGATION_TAG))
    }

    @Test
    fun largeTextKeepsTheActionsBesideATitleThatFits() {
        setHeader(navigation = SheetHeaderNavigation.CLOSE, title = "Loop", fontScale = LARGE_FONT_SCALE)

        assertThat(wholeTitleLines()).isEqualTo(1)
        assertThat(bounds(ACTION_TAG).left).isAtLeast(bounds(TITLE_TAG).right)
    }

    @Test
    fun backHeaderAtLargeTextMovesTheActionsUnderTheSubtitleInLineWithTheTitle() {
        setRecordingLikeHeader()

        val back = bounds(NAVIGATION_TAG)
        val title = bounds(TITLE_TAG)
        val subtitle = bounds(SUBTITLE_TAG)
        val action = bounds(ACTION_TAG)
        assertThat(wholeTitleLines()).isEqualTo(1)
        assertThat(back.right).isAtMost(title.left)
        assertCenteredOnTheTitlesFirstLine(back)
        assertThat(subtitle.top).isAtLeast(title.bottom)
        assertThat(action.top).isAtLeast(subtitle.bottom)
        assertThat(action.left).isEqualTo(title.left)
        assertThat(bounds(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).top).isAtLeast(action.bottom)
        assertFullTouchTarget(back)
    }

    @Test
    fun closeIsReadAfterTheActionsWhenTheyMoveUnderTheTitle() {
        enableScreenReader()
        setHeader(navigation = SheetHeaderNavigation.CLOSE, title = LONG_TITLE)

        assertActionsUnderTitle()
        assertThat(readingOrder(TITLE_TAG, ACTION_TAG, NAVIGATION_TAG))
            .containsExactly(TITLE_TAG, ACTION_TAG, NAVIGATION_TAG)
            .inOrder()
    }

    @Test
    fun backHeaderReadsTheSubtitleBeforeTheActionsBesideIt() {
        enableScreenReader()
        setRecordingLikeHeader(fontScale = 1f)

        assertThat(bounds(ACTION_TAG).left).isAtLeast(bounds(TITLE_TAG).right)
        assertThat(readingOrder(NAVIGATION_TAG, TITLE_TAG, SUBTITLE_TAG, ACTION_TAG))
            .containsExactly(NAVIGATION_TAG, TITLE_TAG, SUBTITLE_TAG, ACTION_TAG)
            .inOrder()
    }

    @Test
    fun backHeaderIsReadInTheSameOrderWhenTheActionsMoveUnderTheTitle() {
        enableScreenReader()
        setRecordingLikeHeader()

        assertActionsUnderTitle()
        assertThat(readingOrder(NAVIGATION_TAG, TITLE_TAG, SUBTITLE_TAG, ACTION_TAG))
            .containsExactly(NAVIGATION_TAG, TITLE_TAG, SUBTITLE_TAG, ACTION_TAG)
            .inOrder()
    }

    @Test
    fun subtitleSitsUnderTheTitleAndContextActionsUnderTheHeaderRow() {
        setContent {
            SheetHeader(
                title = "Recording",
                navigation = SheetHeaderNavigation.BACK,
                onNavigate = {},
                navigationTestTag = NAVIGATION_TAG,
                titleTestTag = TITLE_TAG,
                contextActions = SheetContextActions(showAddPlace = true),
                subtitle = { Text(text = "Paused", modifier = Modifier.testTag(SUBTITLE_TAG)) }
            )
        }

        val title = bounds(TITLE_TAG)
        val subtitle = bounds(SUBTITLE_TAG)
        val chip = bounds(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON)
        assertThat(subtitle.top).isAtLeast(title.bottom)
        assertThat(subtitle.left).isEqualTo(title.left)
        assertThat(chip.top).isAtLeast(subtitle.bottom)
        assertThat(chip.top).isAtLeast(bounds(NAVIGATION_TAG).bottom)
    }

    @Test
    fun navigationCanBeDisabledAndRelabeledByTheScreen() {
        var cancels = 0
        setContent {
            SheetHeader(
                title = "New Place",
                navigation = SheetHeaderNavigation.BACK,
                onNavigate = { cancels += 1 },
                navigationTestTag = NAVIGATION_TAG,
                navigationEnabled = false,
                navigationDescription = "Cancel"
            )
        }

        composeRule.onNodeWithTag(NAVIGATION_TAG)
            .assertContentDescriptionEquals("Cancel")
            .assertIsNotEnabled()
            .performClick()
        assertThat(cancels).isEqualTo(0)
    }

    private fun setHeader(
        navigation: SheetHeaderNavigation,
        title: String = "Thumsee Loop",
        fontScale: Float = 1f,
        actionLabel: String = "Save",
        onNavigate: () -> Unit = {}
    ) {
        setContent(fontScale = fontScale) {
            SheetHeader(
                title = title,
                navigation = navigation,
                onNavigate = onNavigate,
                navigationTestTag = NAVIGATION_TAG,
                titleTestTag = TITLE_TAG
            ) {
                Text(text = actionLabel, modifier = Modifier.testTag(ACTION_TAG))
            }
        }
    }

    /** The recording sheet's header, 200% by default: Back, a title and phase, and a point count. */
    private fun setRecordingLikeHeader(fontScale: Float = LARGE_FONT_SCALE) {
        setContent(fontScale = fontScale) {
            SheetHeader(
                title = "Live Recording",
                navigation = SheetHeaderNavigation.BACK,
                onNavigate = {},
                navigationTestTag = NAVIGATION_TAG,
                titleTestTag = TITLE_TAG,
                contextActions = SheetContextActions(showAddPlace = true),
                subtitle = { Text(text = "Paused", modifier = Modifier.testTag(SUBTITLE_TAG)) }
            ) {
                Text(text = "64 points", modifier = Modifier.testTag(ACTION_TAG))
            }
        }
    }

    private fun setContent(fontScale: Float = 1f, header: @Composable () -> Unit) {
        composeRule.setContent {
            hostView = LocalView.current
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.width(HEADER_WIDTH)) { header() }
                }
            }
        }
    }

    private fun assertActionsUnderTitle() {
        val title = bounds(TITLE_TAG)
        val action = bounds(ACTION_TAG)
        assertThat(action.top).isAtLeast(title.bottom)
        assertThat(action.left).isEqualTo(title.left)
    }

    /** The title's line count, after checking that its last line ends the title, uncut. */
    private fun wholeTitleLines(): Int {
        val layout = textLayout(TITLE_TAG)
        val lastLine = layout.lineCount - 1
        assertThat(layout.getLineEnd(lastLine)).isEqualTo(layout.layoutInput.text.length)
        assertThat(layout.isLineEllipsized(lastLine)).isFalse()
        assertThat(layout.didOverflowHeight).isFalse()
        return layout.lineCount
    }

    private fun assertFullTouchTarget(button: DpRect) {
        assertThat(button.width).isAtLeast(MIN_TOUCH_TARGET)
        assertThat(button.height).isAtLeast(MIN_TOUCH_TARGET)
    }

    private fun assertCenteredOnTheTitlesFirstLine(button: DpRect) {
        val firstLineCenter = with(composeRule.density) {
            val layout = textLayout(TITLE_TAG)
            bounds(TITLE_TAG).top + ((layout.getLineTop(0) + layout.getLineBottom(0)) / 2).toDp()
        }
        val buttonCenter = (button.top + button.bottom) / 2
        assertThat(abs(buttonCenter.value - firstLineCenter.value)).isAtMost(1f)
    }

    private fun bounds(tag: String): DpRect = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private fun textLayout(tag: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
            ?.invoke(results)
        return results.single()
    }

    /** Turns TalkBack on as far as Compose can tell, so it works out the reading order it would give it. */
    private fun enableScreenReader() {
        val manager = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
    }

    /**
     * The order TalkBack reads the nodes tagged [tags] in, from the next-node links Compose hands
     * the screen reader (and repeats under an extra for tests).
     */
    private fun readingOrder(vararg tags: String): List<String> {
        val provider = hostView.accessibilityNodeProvider
        val tagById = tags.associateBy { tag -> composeRule.onNodeWithTag(tag).fetchSemanticsNode().id }
        val next = tagById.keys.associateWith { id ->
            provider.createAccessibilityNodeInfo(id)?.extras?.getInt(TRAVERSAL_BEFORE_EXTRA, -1) ?: -1
        }
        val first = tagById.keys.single { id -> id !in next.values }
        return generateSequence(first) { id -> next.getValue(id).takeIf { it in tagById } }
            .map(tagById::getValue)
            .toList()
    }

    private companion object {
        const val NAVIGATION_TAG = "header-navigation"
        const val TITLE_TAG = "header-title"
        const val ACTION_TAG = "header-action"
        const val SUBTITLE_TAG = "header-subtitle"
        const val TWO_LINE_TITLE = "Thumsee Loop from Bad Reichenhall"
        const val LONG_TITLE = "A very long hike title that cannot possibly fit beside two buttons on a phone"
        const val LARGE_FONT_SCALE = 2f
        const val TRAVERSAL_BEFORE_EXTRA = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"
        val HEADER_WIDTH = 360.dp
        val HEADER_END_PADDING = 8.dp
        val MIN_TOUCH_TARGET = 48.dp
    }
}
