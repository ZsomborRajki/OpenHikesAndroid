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

    private val device = DeviceParametersBuilders.DeviceParameters.Builder()
        .setScreenWidthDp(WATCH_DP)
        .setScreenHeightDp(WATCH_DP)
        .setScreenDensity(2f)
        .setFontScale(1f)
        .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
        .build()

    @Test
    fun aPhoneRecordingIsReadAsItsWholeStateThenItsButton() {
        val content = PhoneRecordingTileContent.from(activity.resources, phoneHike(), nowMonotonicMillis = 0L)

        val root = inflate(content)

        assertThat(read(root)).containsExactly(content.spoken, content.primaryDescription).inOrder()
        assertReadOnceAndButtonApart(root, content)
    }

    @Test
    fun aPausedWatchWalkIsReadAsItsWholeStateThenItsButton() {
        val content = PhoneRecordingTileContent.fromWatch(activity.resources, watchWalk(), nowEpochMillis = NOW_MILLIS)

        val root = inflate(content)

        assertThat(read(root)).containsExactly(
            "Paused on this watch, 1 hour 2 minutes, 5.2 kilometers, Thumsee Loop",
            "Resume recording on this watch"
        ).inOrder()
        assertReadOnceAndButtonApart(root, content)
    }

    @Test
    fun withoutAHikeTheSentenceIsReadThenTheButton() {
        val content = PhoneRecordingTileContent.from(
            activity.resources,
            WatchPhoneLinkState(reach = WatchPhoneReach.OUT_OF_REACH),
            nowMonotonicMillis = 0L
        )

        assertThat(read(inflate(content)))
            .containsExactly("OpenHikes, Bring your phone closer to see its hike here.", "Open")
            .inOrder()
    }

    /**
     * The main slot is one stop of its own that holds every text it draws, none of them read apart,
     * and the button is another, outside it, read as a button by its own description.
     */
    private fun assertReadOnceAndButtonApart(root: View, content: PhoneRecordingTileContent) {
        val main = root.views().single { it.contentDescription?.toString() == content.spoken }
        val button = root.views().single { it.contentDescription?.toString() == content.primaryDescription }
        val mainInfo = main.createAccessibilityNodeInfo()
        val buttonInfo = button.createAccessibilityNodeInfo()
        val drawn = main.views().filterIsInstance<TextView>().toList()

        assertThat(mainInfo.contentDescription?.toString()).isEqualTo(content.spoken)
        assertThat(mainInfo.isFocusable).isTrue()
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

    private fun spokenBy(info: AccessibilityNodeInfo): String? =
        info.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: info.text?.toString()?.takeIf { it.isNotBlank() }

    private fun inflate(content: PhoneRecordingTileContent): View {
        val element = materialScope(activity, device, allowDynamicTheme = false) {
            phoneRecordingTileLayout(
                content = content,
                openApp = clickable(id = "open"),
                primary = content.primaryAction?.let { clickable(action = loadAction(), id = "primary") }
            )
        }
        val parent = FrameLayout(activity)
        activity.setContentView(parent)
        val inflated = TileRenderer(activity, Runnable::run) {}.inflateAsync(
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
        distanceUnit = DistanceUnit.METRIC,
        trailName = "Thumsee Loop",
        hasFix = true
    )

    private companion object {
        const val WATCH_DP = 227
        const val NOW_MILLIS = 1_781_518_200_000L

        /** What the renderer names a button's node, from its button role. */
        const val BUTTON_CLASS = "android.widget.Button"
    }
}
