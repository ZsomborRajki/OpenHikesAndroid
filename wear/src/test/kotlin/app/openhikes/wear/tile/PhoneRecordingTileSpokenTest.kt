package app.openhikes.wear.tile

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.material3.materialScope
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.loadAction
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchCommandWait
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneReach
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.core.testing.declaredAppLocaleTags
import app.openhikes.wear.R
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
 * What TalkBack is given on the tile, read back from the layout the tile builds for every state it
 * has, in every language the watch ships: one description on the main slot, beginning with what
 * records (or the title), then the clock and the distance spelled out and the trail's whole name;
 * nothing else in the main slot or the title described on its own; and the button described apart.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-watch")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneRecordingTileSpokenTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** The small watch at the largest font: the tile has no room to draw [LONG_NAME]. */
    private val device = DeviceParametersBuilders.DeviceParameters.Builder()
        .setScreenWidthDp(SMALL_WATCH_DP)
        .setScreenHeightDp(SMALL_WATCH_DP)
        .setScreenDensity(2f)
        .setFontScale(LARGEST_FONT_SCALE)
        .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
        .build()

    @Test
    fun everyStateIsReadAsOneDescriptionInEveryLanguage() {
        for (tag in declaredAppLocaleTags()) {
            val locale = Locale.forLanguageTag(tag)
            val resources = resources(locale)
            for (state in TileState.entries) {
                val content = state.content(resources)
                val where = "${state.name} in $tag"
                val layout = build(content)
                val described = layout.tileNodes().filter { it.element.description != null }.toList()
                val main = layout.describedAround(content.headline)
                val spoken = main?.description

                assertWithMessage("$where: the main slot's description").that(spoken).isEqualTo(content.spoken)
                assertWithMessage("$where: “$spoken”").that(spoken).startsWith(resources.getString(state.spokenTitle))
                assertWithMessage("$where: the title is read within it").that(layout.describedAround(content.title))
                    .isNull()
                content.detail?.let { detail ->
                    val drawn = layout.drawnTexts().single { it.startsWith(detail) }
                    assertWithMessage("$where: the detail line").that(layout.describedAround(drawn)?.description)
                        .isEqualTo(content.spoken)
                    assertWithMessage("$where: “$spoken” reads the figure drawn, “$detail”").that(spoken)
                        .contains(detail.substringBefore('\u00A0'))
                }
                assertWithMessage("$where: what is described").that(described.map { it.element.description })
                    .containsExactly(content.spoken, content.primaryDescription)
                state.spokenFigures(locale).forEach { figure ->
                    assertWithMessage("$where: “$spoken”").that(spoken).contains(figure)
                }
                if (state.hasClock) {
                    assertWithMessage("$where: “$spoken” reads the clock, not its symbols").that(spoken)
                        .doesNotContain(content.headline)
                }
                state.trail(resources)?.let { trail ->
                    assertWithMessage("$where: “$spoken” ends with the trail").that(spoken).endsWith(trail)
                    assertWithMessage("$where: the name is not drawn").that(layout.drawnTexts().joinToString())
                        .doesNotContain(LONG_NAME)
                }
            }
        }
    }

    /** The English and French a hiker hears, as the screenshot matrix shows those languages. */
    @Test
    fun theTileReadsInWordsInEnglishAndFrench() {
        val english = TileState.entries.associateWith { it.content(resources(Locale.US)).spoken }
        val french = TileState.entries.associateWith { it.content(resources(Locale.FRANCE)).spoken }

        assertThat(english).containsExactlyEntriesIn(
            mapOf(
                TileState.PHONE_RECORDING to
                    "Recording on your phone, 1 hour 2 minutes, 5.2 kilometers, $LONG_NAME",
                TileState.PHONE_PAUSED to
                    "Paused on your phone, 1 hour 2 minutes, 3.2 miles, Last on $LONG_NAME",
                TileState.PHONE_PRESS_WAITING to
                    "Recording on your phone, 1 hour 2 minutes, 5.2 kilometers, $LONG_NAME",
                TileState.PHONE_REFUSED to
                    "Recording on your phone, 1 hour 2 minutes, Finish this hike on your phone.",
                TileState.PHONE_CHECKING to "OpenHikes, Checking your phone…",
                TileState.PHONE_OUT_OF_REACH to "OpenHikes, Bring your phone closer to see its hike here.",
                TileState.PHONE_NOT_RECORDING to
                    "OpenHikes, Start recording in OpenHikes on your phone, and it’ll show up here.",
                TileState.PHONE_KEPT to
                    "OpenHikes, Start recording in OpenHikes on your phone, and it’ll show up here.",
                TileState.WATCH_RECORDING to
                    "Recording on this watch, 1 hour 2 minutes, 3.2 miles, $LONG_NAME",
                TileState.WATCH_PAUSED to "Paused on this watch, 1 hour 2 minutes, 3.2 miles, $LONG_NAME",
                TileState.WATCH_AUTO_PAUSED to
                    "Auto-paused, On this watch, 1 hour 2 minutes, 3.2 miles, $LONG_NAME",
                TileState.WATCH_INTERRUPTED to "OpenHikes, Hike interrupted, 5.2 kilometers",
                TileState.WATCH_UNSAVED to "OpenHikes, Hike not saved, 5.2 kilometers",
                TileState.WATCH_UNREADABLE to "OpenHikes, Hike interrupted"
            )
        )
        assertThat(french[TileState.PHONE_RECORDING])
            .isEqualTo("Enregistrement sur votre téléphone, 1\u00A0heure 2 minutes, 5,2\u00A0kilomètres, $LONG_NAME")
        assertThat(french[TileState.WATCH_PAUSED])
            .isEqualTo("En pause sur cette montre, 1\u00A0heure 2 minutes, 3,2\u00A0miles, $LONG_NAME")
    }

    @Test
    fun theTileDrawsAndSpeaksTheConfiguredFiguresWhenItsWordsFallBackToEnglish() {
        val arabic = TileState.PHONE_RECORDING.content(resources(Locale.forLanguageTag("ar-EG")))
        val serbian = TileState.PHONE_RECORDING.content(resources(Locale.forLanguageTag("sr-RS")))
        val localArabicWalk = TileState.WATCH_PAUSED.content(resources(Locale.forLanguageTag("ar-EG")))

        assertThat(arabic.headline).isEqualTo("١\u00A0h ٠٢\u00A0min")
        assertThat(arabic.detail).isEqualTo("٥٫٢\u00A0km")
        assertThat(arabic.spoken).isEqualTo("Recording on your phone, ١ hour ٢ minutes, ٥٫٢ kilometers, $LONG_NAME")
        val layout = build(arabic)
        assertThat(layout.drawnTexts()).containsAtLeast(arabic.headline, arabic.detail)
        assertThat(layout.describedAround(arabic.headline)?.description).isEqualTo(arabic.spoken)
        assertThat(serbian.detail).isEqualTo("5,2\u00A0km")
        assertThat(serbian.spoken).isEqualTo("Recording on your phone, 1 hour 2 minutes, 5,2 kilometers, $LONG_NAME")
        assertThat(localArabicWalk.detail).isEqualTo("٣٫٢\u00A0mi")
        assertThat(localArabicWalk.spoken).isEqualTo("Paused on this watch, ١ hour ٢ minutes, ٣٫٢ miles, $LONG_NAME")
    }

    /** A name is read as stored, but for what has to be flattened to be read: breaks and invisible marks. */
    @Test
    fun aNameIsReadWholeWithItsBreaksFlattened() {
        val walk = TileState.watchWalk(isPaused = false).copy(trailName = "Kienberg\nRidge\u00AD\u200BTrail 🌲")

        val content = PhoneRecordingTileContent.fromWatch(
            resources(Locale.US),
            walk,
            DistanceUnit.IMPERIAL,
            nowEpochMillis = NOW_EPOCH_MILLIS
        )

        assertThat(content.spoken).endsWith(", Kienberg RidgeTrail 🌲")
    }

    private fun build(content: PhoneRecordingTileContent): LayoutElementBuilders.LayoutElement =
        materialScope(context, device, allowDynamicTheme = false) {
            phoneRecordingTileLayout(
                content = content,
                openApp = clickable(id = "open"),
                primary = content.primaryAction?.let { clickable(action = loadAction(), id = "primary") }
            )
        }

    private fun resources(locale: Locale): Resources {
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
        return context.createConfigurationContext(configuration).resources
    }

    /** Every state the tile draws, and what TalkBack must hear in each. */
    private enum class TileState(val spokenTitle: Int, val hasClock: Boolean = false, val hasTrail: Boolean = false) {
        PHONE_RECORDING(R.string.ongoing_recording_title, hasClock = true, hasTrail = true),
        PHONE_PAUSED(R.string.ongoing_paused_title, hasClock = true, hasTrail = true),
        PHONE_PRESS_WAITING(R.string.ongoing_recording_title, hasClock = true, hasTrail = true),
        PHONE_REFUSED(R.string.ongoing_recording_title, hasClock = true),
        PHONE_CHECKING(R.string.app_name),
        PHONE_OUT_OF_REACH(R.string.app_name),
        PHONE_NOT_RECORDING(R.string.app_name),

        /**
         * A Stop from the watch that a phone launch unable to open its saved hikes kept to save
         * later: the hike has ended there, so the tile reads as no hike on the phone, and the note
         * saying it was kept is the watch app's, where Stop was pressed.
         */
        PHONE_KEPT(R.string.app_name),
        WATCH_RECORDING(R.string.watch_recording_title, hasClock = true, hasTrail = true),
        WATCH_PAUSED(R.string.watch_paused_title, hasClock = true, hasTrail = true),
        WATCH_AUTO_PAUSED(R.string.watch_auto_paused_title, hasClock = true, hasTrail = true),
        WATCH_INTERRUPTED(R.string.app_name),
        WATCH_UNSAVED(R.string.app_name),
        WATCH_UNREADABLE(R.string.app_name);

        fun content(resources: Resources): PhoneRecordingTileContent = when (this) {
            PHONE_RECORDING -> phone(resources, phoneHike(WatchPhoneRecordingState.RECORDING))
            // In miles: the unit drawn and read is the one asked for, not the reading's own.
            PHONE_PAUSED -> phone(
                resources,
                phoneHike(WatchPhoneRecordingState.PAUSED, stale = true),
                DistanceUnit.IMPERIAL
            )
            PHONE_PRESS_WAITING -> phoneHike(WatchPhoneRecordingState.RECORDING).let { state ->
                val (wait, _) = checkNotNull(
                    state.wait.press(WatchRecordingAction.PAUSE, id = "p", recordingToken = "s")
                )
                phone(resources, state.copy(wait = wait))
            }
            PHONE_REFUSED -> phone(
                resources,
                phoneHike(WatchPhoneRecordingState.RECORDING)
                    .copy(wait = WatchCommandWait(refusal = WatchCommandRefusal.FINISH_ON_PHONE))
            )
            PHONE_CHECKING -> phone(resources, WatchPhoneLinkState().checking(0L))
            PHONE_OUT_OF_REACH -> phone(resources, WatchPhoneLinkState(reach = WatchPhoneReach.OUT_OF_REACH))
            PHONE_NOT_RECORDING -> phone(resources, WatchPhoneLinkState().checking(0L).silent(0L))
            PHONE_KEPT -> phone(
                resources,
                phoneHike(WatchPhoneRecordingState.IDLE)
                    .copy(wait = WatchCommandWait(refusal = WatchCommandRefusal.KEPT_UNSAVED))
            )
            WATCH_RECORDING -> PhoneRecordingTileContent.fromWatch(
                resources,
                watchWalk(isPaused = false),
                DistanceUnit.IMPERIAL,
                NOW_EPOCH_MILLIS
            )
            WATCH_PAUSED, WATCH_AUTO_PAUSED -> PhoneRecordingTileContent.fromWatch(
                resources,
                watchWalk(isPaused = true).copy(isAutoPaused = this == WATCH_AUTO_PAUSED),
                DistanceUnit.IMPERIAL,
                NOW_EPOCH_MILLIS
            )
            WATCH_INTERRUPTED -> PhoneRecordingTileContent.waitingOnHiker(
                resources,
                WatchRecordingState.Interrupted(METERS, stoppedAtEpochMillis = 0L),
                DistanceUnit.METRIC
            )
            WATCH_UNSAVED -> PhoneRecordingTileContent.waitingOnHiker(
                resources,
                WatchRecordingState.Unsaved(METERS),
                DistanceUnit.METRIC
            )
            WATCH_UNREADABLE -> PhoneRecordingTileContent.waitingOnHiker(
                resources,
                WatchRecordingState.Unreadable(),
                DistanceUnit.METRIC
            )
        }

        /** The trail's name as TalkBack must read it, or `null` where the state shows none. */
        fun trail(resources: Resources): String? = when {
            !hasTrail -> null
            this == PHONE_PAUSED -> resources.getString(R.string.trail_last_on, LONG_NAME)
            else -> LONG_NAME
        }

        /**
         * The figures this state reads, in ICU's own long units for [locale], built here apart from
         * the formatter: an hour and two minutes, and 5.2 km or, on an imperial walk (the watch's,
         * and the phone's paused one), 3.2 mi.
         */
        fun spokenFigures(locale: Locale): List<String> {
            val wide = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE)
            val tenths = MeasureFormat.getInstance(
                android.icu.util.ULocale.forLocale(locale),
                MeasureFormat.FormatWidth.WIDE,
                android.icu.text.NumberFormat.getInstance(locale).apply {
                    minimumFractionDigits = 1
                    maximumFractionDigits = 1
                }
            )
            val clock = listOf(wide.format(Measure(1, MeasureUnit.HOUR)), wide.format(Measure(2, MeasureUnit.MINUTE)))
            return when (this) {
                PHONE_RECORDING, PHONE_PRESS_WAITING ->
                    clock + tenths.format(Measure(KILOMETERS, MeasureUnit.KILOMETER))
                PHONE_PAUSED -> clock + tenths.format(Measure(MILES, MeasureUnit.MILE))
                PHONE_REFUSED -> clock
                WATCH_RECORDING, WATCH_PAUSED, WATCH_AUTO_PAUSED ->
                    clock + tenths.format(Measure(MILES, MeasureUnit.MILE))
                WATCH_INTERRUPTED, WATCH_UNSAVED -> listOf(tenths.format(Measure(KILOMETERS, MeasureUnit.KILOMETER)))
                PHONE_CHECKING, PHONE_OUT_OF_REACH, PHONE_NOT_RECORDING, PHONE_KEPT, WATCH_UNREADABLE -> emptyList()
            }
        }

        companion object {
            fun phone(
                resources: Resources,
                state: WatchPhoneLinkState,
                distanceUnit: DistanceUnit = DistanceUnit.METRIC
            ) = PhoneRecordingTileContent.from(resources, state, distanceUnit, nowMonotonicMillis = 0L)

            fun phoneHike(state: WatchPhoneRecordingState, stale: Boolean = false): WatchPhoneLinkState =
                WatchPhoneLinkState().received(
                    WatchPhoneRecording(
                        state = state,
                        elapsedSeconds = ELAPSED_SECONDS,
                        distanceMeters = METERS,
                        trailName = LONG_NAME,
                        isTrailNameStale = stale,
                        updatedAtEpochMillis = 1L
                    ),
                    atMonotonicMillis = 0L
                )

            fun watchWalk(isPaused: Boolean) = WatchRecordingState.Active(
                walkId = "walk-1",
                clock = WatchWalkClock(
                    activeMillisAtAnchor = (ELAPSED_SECONDS * MILLIS_PER_SECOND).toLong(),
                    anchorEpochMillis = NOW_EPOCH_MILLIS,
                    isRunning = !isPaused
                ),
                distanceMeters = METERS,
                trailName = LONG_NAME,
                hasFix = true
            )
        }
    }

    private companion object {
        const val SMALL_WATCH_DP = 192
        const val LARGEST_FONT_SCALE = 1.24f
        const val NOW_EPOCH_MILLIS = 1_781_518_200_000L
        const val ELAPSED_SECONDS = 3_754.0
        const val MILLIS_PER_SECOND = 1000.0
        const val METERS = 5_230.0
        const val KILOMETERS = 5.2
        const val MILES = 3.2

        /** Longer than the detail line has room for on any watch: drawn nowhere, read everywhere. */
        const val LONG_NAME = "Kienbergklamm and Ristfeuchthorn ridge via the Thumsee shore"
    }
}
