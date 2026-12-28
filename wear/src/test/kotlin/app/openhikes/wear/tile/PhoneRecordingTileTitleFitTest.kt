package app.openhikes.wear.tile

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.testing.declaredAppLocaleTags
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchWalkClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The tile's title slot is one line, and a title wider than it ends in an ellipsis. Measures every
 * title the tile shows, for the phone's hike and the watch's own, in every language the app ships,
 * against that slot on a small (192 dp) round watch, at the default font size and the largest.
 *
 * The slot and the type are ProtoLayout Material 3's: the title slot spans the screen less 14.5%
 * on each side, in Title Small (14 sp, weight 500, width 110, tracking 0.4 sp). The measure is
 * pinned to where the screenshot renderer cut the old titles, to within a letter.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-watch-xhdpi")
class PhoneRecordingTileTitleFitTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Where the slot cut titles in the goldens: what they showed fits, one more letter does not. */
    @Test
    fun theMeasureCutsWhereTheRendererCut() {
        val cuts = listOf(
            Triple("Paused on your ph…", "Paused on your pho…", DEFAULT_FONT_SCALE),
            Triple("Téléphone hors de…", "Téléphone hors de …", DEFAULT_FONT_SCALE),
            Triple("En pause sur le tél…", "En pause sur le télé…", DEFAULT_FONT_SCALE),
            Triple("Phone out of r…", "Phone out of re…", LARGEST_FONT_SCALE),
            Triple("Téléphone hor…", "Téléphone hors…", LARGEST_FONT_SCALE)
        )
        for ((shown, longer, fontScale) in cuts) {
            assertWithMessage("“$shown” at $fontScale").that(fitsTheSlot(shown, fontScale)).isTrue()
            assertWithMessage("“$longer” at $fontScale").that(fitsTheSlot(longer, fontScale)).isFalse()
        }
        assertThat(fitsTheSlot("Phone out of reach", DEFAULT_FONT_SCALE)).isTrue()
    }

    @Test
    fun everyTitleFitsOneLineOnASmallWatchInEveryLanguage() {
        val misfits = declaredAppLocaleTags().flatMap { tag ->
            listOf(DEFAULT_FONT_SCALE, LARGEST_FONT_SCALE).flatMap { fontScale ->
                val resources = configured(Locale.forLanguageTag(tag), fontScale).resources
                val phone = STATES.map {
                    PhoneRecordingTileContent.from(resources, it, DistanceUnit.METRIC, nowMonotonicMillis = 0L)
                }
                val watch = WATCH_WALKS.map {
                    PhoneRecordingTileContent.fromWatch(resources, it, DistanceUnit.METRIC, nowEpochMillis = 0L)
                }
                (phone + watch).map { it.title }
                    .filterNot { fitsTheSlot(it, fontScale) }
                    .map { "“$it” in $tag at font scale $fontScale" }
            }
        }

        assertThat(misfits).isEmpty()
    }

    @Test
    fun watchTitlesDistinguishRecordingManualPauseAndAutoPauseInEveryLanguage() {
        for (tag in declaredAppLocaleTags()) {
            val resources = configured(Locale.forLanguageTag(tag), DEFAULT_FONT_SCALE).resources
            val titles = WATCH_WALKS.map {
                PhoneRecordingTileContent.fromWatch(resources, it, DistanceUnit.METRIC, nowEpochMillis = 0L).title
            }
            assertWithMessage("Watch recording titles in $tag").that(titles).containsNoDuplicates()
        }
    }

    private fun fitsTheSlot(title: String, fontScale: Float): Boolean = width(title, fontScale) <= slotWidth()

    private fun width(title: String, fontScale: Float): Float {
        val metrics = configured(Locale.US, fontScale).resources.displayMetrics
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, TITLE_WEIGHT, false)
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TITLE_SIZE_SP, metrics)
            letterSpacing = TITLE_TRACKING_SP / TITLE_SIZE_SP
            fontVariationSettings = "'wght' $TITLE_WEIGHT, 'wdth' $TITLE_WIDTH"
        }
        return paint.measureText(title)
    }

    private fun slotWidth(): Float {
        val metrics = context.resources.displayMetrics
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, SMALL_WATCH_DP * TITLE_SLOT_FRACTION, metrics)
    }

    private fun configured(locale: Locale, fontScale: Float): Context {
        val configuration = Configuration(context.resources.configuration).apply {
            setLocale(locale)
            this.fontScale = fontScale
        }
        return context.createConfigurationContext(configuration)
    }

    private companion object {
        const val SMALL_WATCH_DP = 192f
        const val TITLE_SLOT_FRACTION = 1f - 2 * 0.145f
        const val TITLE_SIZE_SP = 14f
        const val TITLE_TRACKING_SP = 0.4f
        const val TITLE_WEIGHT = 500
        const val TITLE_WIDTH = 110
        const val DEFAULT_FONT_SCALE = 1f
        const val LARGEST_FONT_SCALE = 1.24f

        private fun hike(state: WatchPhoneRecordingState) = WatchPhoneLinkState().received(
            WatchPhoneRecording(
                state = state,
                elapsedSeconds = 60.0,
                distanceMeters = 100.0,
                distanceUnit = DistanceUnit.METRIC,
                updatedAtEpochMillis = 1L
            ),
            atMonotonicMillis = 0L
        )

        val STATES = listOf(
            hike(WatchPhoneRecordingState.RECORDING),
            hike(WatchPhoneRecordingState.PAUSED),
            WatchPhoneLinkState().phoneLost(),
            WatchPhoneLinkState().checking(0L).silent(0L),
            WatchPhoneLinkState()
        )

        /** The watch's own walk: recording, paused, and paused by itself. */
        val WATCH_WALKS = listOf(false, true).map { paused ->
            WatchRecordingState.Active(
                walkId = "walk-1",
                clock = WatchWalkClock(60_000L, 0L, isRunning = !paused),
                distanceMeters = 100.0,
                trailName = null,
                hasFix = true
            )
        }.let { walks -> walks + walks.last().copy(isAutoPaused = true) }
    }
}
