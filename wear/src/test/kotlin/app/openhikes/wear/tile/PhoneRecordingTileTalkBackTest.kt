package app.openhikes.wear.tile

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.material3.materialScope
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.loadAction
import androidx.wear.tiles.renderer.TileRenderer
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneReach
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchWalkClock
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The tile as a watch inflates it, through the tiles renderer and protolayout-renderer at the
 * versions the app builds against, in a window, read as an accessibility service reads views: only
 * a view important for accessibility reaches TalkBack, by its description or its text. The renderer
 * marks every text it draws as not important unless its element carries a description of its own,
 * so a description on the wrong element, or none, shows here as a tile TalkBack reads nothing of
 * but its title and its button. The renderer is a debug dependency of the app, which only unit
 * tests use (`wear/build.gradle.kts` says why).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class PhoneRecordingTileTalkBackTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val clicks = mutableListOf<String>()

    private val device = DeviceParametersBuilders.DeviceParameters.Builder()
        .setScreenWidthDp(WATCH_DP)
        .setScreenHeightDp(WATCH_DP)
        .setScreenDensity(2f)
        .setFontScale(1f)
        .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
        .build()

    @Test
    fun aPhoneRecordingIsReadAsItsWholeStateThenItsButton() {
        val content = PhoneRecordingTileContent.from(
            activity.resources,
            phoneHike(),
            DistanceUnit.METRIC,
            nowMonotonicMillis = 0L
        )

        val root = inflate(content)

        assertThat(read(root)).containsExactly(content.spoken, content.primaryDescription).inOrder()
        assertReadOnceAndButtonApart(root, content)
    }

    @Test
    fun aPausedWatchWalkIsReadAsItsWholeStateThenItsButton() {
        val content = PhoneRecordingTileContent.fromWatch(
            activity.resources,
            watchWalk(),
            DistanceUnit.METRIC,
            nowEpochMillis = NOW_MILLIS
        )

        val root = inflate(content)

        assertThat(read(root)).containsExactly(
            "Paused on this watch, 1 hour 2 minutes, 5.2 kilometers, Thumsee Loop",
            "Resume recording on this watch"
        ).inOrder()
        assertReadOnceAndButtonApart(root, content)
    }

    /**
     * While a press waits, the button opens the app: it is read as the state it shows, then as what
     * a double tap on it does, and a double tap opens the app.
     */
    @Test
    fun aWaitingPressIsReadAsItsStateThenWhatItDoes() {
        val held = phoneHike()
        val (wait, _) = checkNotNull(held.wait.press(WatchRecordingAction.PAUSE, id = "p", recordingToken = "s"))
        val content = PhoneRecordingTileContent.from(
            activity.resources,
            held.copy(wait = wait),
            DistanceUnit.METRIC,
            nowMonotonicMillis = 0L
        )

        val root = inflate(content)

        assertThat(read(root)).containsExactly(content.spoken, "Pausing…, Open").inOrder()
        assertReadOnceAndButtonApart(root, content)
        root.views().single { it.contentDescription?.toString() == "Pausing…, Open" }.performClick()
        assertThat(clicked()).containsExactly(OPEN_ID)
    }

    /**
     * A tap anywhere but the button opens the app, as it did before the main slot was its own stop:
     * on the clock and the distance it is now the main slot's own tap, with the same action, and
     * outside it the whole tile's. The button does its own.
     */
    @Test
    fun aTapOutsideTheButtonOpensTheApp() {
        val content = PhoneRecordingTileContent.from(
            activity.resources,
            phoneHike(),
            DistanceUnit.METRIC,
            nowMonotonicMillis = 0L
        )
        val root = inflate(content)
        val tile = root.views().first { it.hasOnClickListeners() }
        val main = root.views().single { it.contentDescription?.toString() == content.spoken }
        val button = root.views().single { it.contentDescription?.toString() == content.primaryDescription }

        for (view in listOf(tile, main, button)) view.performClick()

        assertThat(clicked()).containsExactly(OPEN_ID, OPEN_ID, PRIMARY_ID).inOrder()
        assertThat(main.views().toList()).doesNotContain(tile)
        assertThat(tile.views().toList()).containsAtLeast(main, button)
    }

    @Test
    fun withoutAHikeTheSentenceIsReadThenTheButton() {
        val content = PhoneRecordingTileContent.from(
            activity.resources,
            WatchPhoneLinkState(reach = WatchPhoneReach.OUT_OF_REACH),
            DistanceUnit.METRIC,
            nowMonotonicMillis = 0L
        )

        assertThat(read(inflate(content)))
            .containsExactly("OpenHikes, Bring your phone closer to see its hike here.", "Open")
            .inOrder()
    }

    /**
     * The main slot is one stop of its own that holds every text it draws, none of them read apart,
     * and a double tap on it opens the app; the button is another, outside it, read as a button by
     * its own description. They are the only two stops, in the order they are drawn, and the tile
     * around them, which opens the app too, has nothing of its own to read.
     */
    private fun assertReadOnceAndButtonApart(root: View, content: PhoneRecordingTileContent) {
        val main = root.views().single { it.contentDescription?.toString() == content.spoken }
        val button = root.views().single { it.contentDescription?.toString() == content.primaryDescription }
        val mainInfo = main.createAccessibilityNodeInfo()
        val buttonInfo = button.createAccessibilityNodeInfo()
        val drawn = main.views().filterIsInstance<TextView>().toList()

        assertThat(stops(root)).containsExactly(main, button).inOrder()
        assertThat(mainInfo.contentDescription?.toString()).isEqualTo(content.spoken)
        assertThat(mainInfo.isFocusable).isTrue()
        assertThat(mainInfo.isClickable).isTrue()
        assertThat(mainInfo.actionList).contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        assertThat(mainInfo.className?.toString()).isNotEqualTo(BUTTON_CLASS)
        assertThat(drawn.map { it.text.toString() }).contains(content.headline)
        assertThat(drawn.map { it.text.toString() }.any { it.startsWith(checkNotNull(content.detail)) }).isTrue()
        assertThat(drawn.none { it.isImportantForAccessibility }).isTrue()
        assertThat(buttonInfo.contentDescription?.toString()).isEqualTo(content.primaryDescription)
        assertThat(buttonInfo.isClickable).isTrue()
        assertThat(buttonInfo.className?.toString()).isEqualTo(BUTTON_CLASS)
        assertThat(main.views().toList()).doesNotContain(button)
        assertThat(button.views().toList()).doesNotContain(main)
    }

    /**
     * What a screen reader can find in [root], in the order it comes to it: the description, or the
     * text, of each view important for accessibility, as that view's node gives it.
     */
    private fun read(root: View): List<String> = root.views()
        .filter { it.isImportantForAccessibility }
        .map(View::createAccessibilityNodeInfo)
        .mapNotNull(::spokenBy)
        .toList()

    /**
     * The views TalkBack stops on in [root], in the order it comes to them: each one it can focus or
     * act on that has words of its own to read. A view that only holds others' words is passed over.
     */
    private fun stops(root: View): List<View> = root.views()
        .filter { it.isImportantForAccessibility }
        .filter { view ->
            val info = view.createAccessibilityNodeInfo()
            (info.isFocusable || info.isClickable) && spokenBy(info) != null
        }
        .toList()

    /** The ids of the clickables tapped so far, which the renderer hands back for a load action. */
    private fun clicked(): List<String> {
        shadowOf(Looper.getMainLooper()).idle()
        return clicks.toList()
    }

    private fun spokenBy(info: AccessibilityNodeInfo): String? =
        info.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: info.text?.toString()?.takeIf { it.isNotBlank() }

    private fun inflate(content: PhoneRecordingTileContent): View {
        val element = materialScope(activity, device, allowDynamicTheme = false) {
            phoneRecordingTileLayout(
                content = content,
                openApp = clickable(action = loadAction(), id = OPEN_ID),
                primary = content.primaryAction?.let { clickable(action = loadAction(), id = PRIMARY_ID) }
            )
        }
        val parent = FrameLayout(activity)
        activity.setContentView(parent)
        val inflated = TileRenderer(activity, Runnable::run) { clicks += it.lastClickableId }.inflateAsync(
            LayoutElementBuilders.Layout.fromLayoutElement(element),
            ResourceBuilders.Resources.Builder().setVersion("1").build(),
            parent
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(inflated.isDone).isTrue()
        return inflated.get()
    }

    /** [this] and every view inside it, in drawing order. */
    private fun View.views(): Sequence<View> = sequence {
        yield(this@views)
        if (this@views is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).views())
        }
    }

    private fun phoneHike(): WatchPhoneLinkState = WatchPhoneLinkState().received(
        WatchPhoneRecording(
            state = WatchPhoneRecordingState.RECORDING,
            elapsedSeconds = 3_754.0,
            distanceMeters = 5_230.0,
            distanceUnit = DistanceUnit.METRIC,
            trailName = "Thumsee Loop",
            updatedAtEpochMillis = 1L
        ),
        atMonotonicMillis = 0L
    )

    private fun watchWalk() = WatchRecordingState.Active(
        walkId = "walk-1",
        clock = WatchWalkClock(activeMillisAtAnchor = 3_754_000L, anchorEpochMillis = NOW_MILLIS, isRunning = false),
        distanceMeters = 5_230.0,
        trailName = "Thumsee Loop",
        hasFix = true
    )

    private companion object {
        const val WATCH_DP = 227
        const val OPEN_ID = "open"
        const val PRIMARY_ID = "primary"
        const val NOW_MILLIS = 1_781_518_200_000L

        /** What the renderer names a button's node, from its button role. */
        const val BUTTON_CLASS = "android.widget.Button"
    }
}
