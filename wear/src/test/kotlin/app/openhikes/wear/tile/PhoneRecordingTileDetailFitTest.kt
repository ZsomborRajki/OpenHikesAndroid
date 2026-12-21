package app.openhikes.wear.tile

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.wear.format.WatchFigureFormatter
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
 * The tile's detail line, laid out by the platform's own line breaker: wherever [TileDetailLine]
 * keeps a trail's name, the whole line fits its two lines, broken only between words, in each of
 * [TileReferenceFaces]' six faces, on every watch of the screenshot matrix and in every language
 * the app ships. Its estimate is never narrower than any of them draws a word.
 *
 * The text is Body Small as ProtoLayout asks for it (12 sp, tracking 0.4 sp; the weight is the
 * face's), in the main slot's width: the screen less the primary layout's side margins.
 */
// Native graphics measures real glyphs and breaks lines as the watch does.
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-watch-xhdpi")
class PhoneRecordingTileDetailFitTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun everyLineTheTileKeepsANameInFitsWhole() {
        val kept = SHIPPED_LOCALES.flatMap { tag ->
            SCREENS.flatMap { screen ->
                val resources = configured(Locale.forLanguageTag(tag), screen.fontScale).resources
                NAMES.flatMap { name -> lines(resources, name) }
                    .map { (detail, trail) -> TileDetailLine.text(detail, trail, screen) }
                    .filter { it.contains(TileDetailLine.SEPARATOR) }
                    .distinct()
                    .map { Triple(it, tag, screen) }
            }
        }
        val misfits = TileReferenceFaces.all.flatMap { (face, typeface) ->
            kept.filterNot { (line, _, screen) -> fitsWhole(line, screen, typeface) }
                .map { (line, tag, screen) -> "“$line” in $tag on $screen in $face" }
        }

        // The estimate still keeps most names where there is room.
        assertThat(kept.size).isGreaterThan(MIN_KEPT_LINES)
        assertThat(misfits).isEmpty()
    }

    @Test
    fun theEstimateIsNeverNarrowerThanAnyFaceDrawsAWord() {
        val words = NAMES.flatMap { TileDetailLine.shownName(it).split(' ') } +
            SHIPPED_LOCALES.flatMap { tag ->
                lines(configured(Locale.forLanguageTag(tag), 1f).resources, "x")
                    .flatMap { (detail, trail) -> (detail + TileDetailLine.SEPARATOR + trail).split(' ') }
            }
        val narrower = TileReferenceFaces.all.flatMap { (face, typeface) ->
            SCREENS.flatMap { screen ->
                words.distinct().mapNotNull { word ->
                    val estimated = TileDetailLine.widthDp(word, screen)
                    val measured = measuredDp(word, screen, typeface)
                    "“$word” on $screen in $face: $estimated < $measured dp".takeIf { estimated < measured }
                }
            }
        }

        assertThat(narrower).isEmpty()
    }

    /**
     * The price of an estimate that allows for wider faces: the name the "just does not fit" golden
     * leaves out would have fitted two lines in every one of the six.
     */
    @Test
    fun theNameTheEstimateJustLeavesOutWouldStillHaveFittedEveryFace() {
        val line = "5.2\u00A0km" + TileDetailLine.SEPARATOR + JUST_DOES_NOT_FIT

        assertThat(TileDetailLine.text("5.2\u00A0km", JUST_DOES_NOT_FIT, SMALL)).doesNotContain(JUST_DOES_NOT_FIT)
        for ((face, typeface) in TileReferenceFaces.all) {
            assertWithMessage(face).that(fitsWhole(line, SMALL, typeface)).isTrue()
        }
    }

    /** What the goldens show: the fixtures' trail on the matrix's watches, in English and French. */
    @Test
    fun theGoldensShowTheNameWhereItFitsAndTheDistanceAloneWhereItDoesNot() {
        val shown = mapOf(
            Triple("en", 192f, 1f) to true,
            Triple("en", 227f, 1f) to true,
            Triple("en", 192f, LARGEST_FONT_SCALE) to false,
            Triple("fr", 192f, 1f) to true,
            Triple("fr", 192f, LARGEST_FONT_SCALE) to false
        )
        for ((key, expected) in shown) {
            val (tag, width, fontScale) = key
            val resources = configured(Locale.forLanguageTag(tag), fontScale).resources
            val distance = WatchFigureFormatter.distance(resources, FIXTURE_METERS, DistanceUnit.METRIC)
            val line = TileDetailLine.text(distance, FIXTURE_NAME, TileScreen(width, fontScale))
            assertWithMessage("“$line” in $tag at $width dp, font scale $fontScale")
                .that(line.endsWith(FIXTURE_NAME))
                .isEqualTo(expected)
        }
    }

    /** The lines a walk on [name] puts on the tile: the phone's, fresh and stale, and the watch's. */
    private fun lines(resources: Resources, name: String): List<Pair<String, String>> {
        val phone = listOf(false, true).map { stale ->
            WatchPhoneLinkState().received(
                WatchPhoneRecording(
                    state = WatchPhoneRecordingState.RECORDING,
                    elapsedSeconds = 3_754.0,
                    distanceMeters = 15_230.0,
                    distanceUnit = DistanceUnit.METRIC,
                    trailName = name,
                    isTrailNameStale = stale,
                    updatedAtEpochMillis = 1L
                ),
                atMonotonicMillis = 0L
            )
        }.map { PhoneRecordingTileContent.from(resources, it, nowMonotonicMillis = 0L) }
        val watch = PhoneRecordingTileContent.fromWatch(
            resources,
            WatchRecordingState.Active(
                walkId = "walk-1",
                clock = WatchWalkClock(60_000L, 0L, isRunning = true),
                distanceMeters = 15_230.0,
                distanceUnit = DistanceUnit.IMPERIAL,
                trailName = name,
                hasFix = true
            ),
            nowEpochMillis = 0L
        )
        return (phone + watch).map { checkNotNull(it.detail) to checkNotNull(it.trail) }
    }

    /** Whether [line] lays out in the tile's lines in [typeface], every break between words or after a dash. */
    private fun fitsWhole(line: String, screen: TileScreen, typeface: Typeface): Boolean {
        val width = px(TileDetailLine.roomDp(screen)).toInt()
        val layout = StaticLayout.Builder.obtain(line, 0, line.length, paint(screen, typeface), width)
            .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setIncludePad(false)
            .build()
        val breaksBetweenWords = (0 until layout.lineCount - 1).all { breaksBetweenWords(line, layout.getLineEnd(it)) }
        return layout.lineCount <= TileDetailLine.MAX_LINES && breaksBetweenWords
    }

    /**
     * Whether a line ending at [end] ends between words: after a space or a dash, or between two
     * characters of a script written without spaces, which wraps between any two.
     */
    private fun breaksBetweenWords(line: String, end: Int): Boolean =
        line[end - 1] in BREAKS || (isWrittenWithoutSpaces(line[end - 1]) && isWrittenWithoutSpaces(line[end]))

    private fun isWrittenWithoutSpaces(char: Char): Boolean =
        Character.UnicodeScript.of(char.code) in UNSPACED_SCRIPTS || char == PROLONGED_SOUND_MARK

    private fun measuredDp(text: String, screen: TileScreen, typeface: Typeface): Float =
        paint(screen, typeface).measureText(text) / px(1f)

    private fun paint(screen: TileScreen, typeface: Typeface) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = typeface
        textSize = px(TileDetailLine.BODY_SMALL_SIZE_SP * screen.fontScale)
        letterSpacing = TileDetailLine.BODY_SMALL_TRACKING_SP / TileDetailLine.BODY_SMALL_SIZE_SP
    }

    private fun px(dp: Float): Float = dp * context.resources.displayMetrics.density

    private fun configured(locale: Locale, fontScale: Float): Context {
        val configuration = Configuration(context.resources.configuration).apply {
            setLocale(locale)
            this.fontScale = fontScale
        }
        return context.createConfigurationContext(configuration)
    }

    private companion object {
        const val LARGEST_FONT_SCALE = 1.24f
        val SMALL = TileScreen(192f, 1f)

        /** `WatchScreenshotFixtures`' walk, and the name one letter too long for the small watch's tile. */
        const val FIXTURE_NAME = "Kienbergklamm to Thumsee"
        const val FIXTURE_METERS = 5_230.0
        const val JUST_DOES_NOT_FIT = "Kienbergklamm and Ristfeuchthorn huts"

        /** Of the 6,324 lines, 17 languages × 4 screens × 31 names × 3 lines, 3,971 keep their name today. */
        const val MIN_KEPT_LINES = 3_500

        /** Where the line breaker may end a line without cutting a word. */
        val BREAKS = setOf(' ', '-', '–', '—', '/')

        val UNSPACED_SCRIPTS = setOf(
            Character.UnicodeScript.HAN,
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA
        )

        /** `ー`, common to Hiragana and Katakana. */
        const val PROLONGED_SOUND_MARK = 'ー'

        /** The matrix's watches, and the large one at the largest font too. */
        val SCREENS = listOf(
            TileScreen(192f, 1f),
            TileScreen(227f, 1f),
            TileScreen(192f, LARGEST_FONT_SCALE),
            TileScreen(227f, LARGEST_FONT_SCALE)
        )

        /** `app/src/main/res/xml/locales_config.xml`, the languages the watch's strings ship in. */
        val SHIPPED_LOCALES = listOf(
            "en-US", "de", "fr", "es", "it", "ru", "pl", "uk", "ro", "nl", "hr", "tr", "el", "hu", "cs", "pt-BR",
            "pt-PT", "ja"
        )

        /**
         * Trail names short and long, with capitals, compounds, dashes and slashes, the scripts of
         * those languages and their neighbors', and the line breaks, tabs and decomposed accents an
         * imported track's name can carry.
         */
        val NAMES = listOf(
            FIXTURE_NAME,
            "Thumsee Loop",
            "Rinnkendlsteig",
            "Kienbergklamm and Ristfeuchthorn hut",
            JUST_DOES_NOT_FIT,
            "Kienbergklamm and Ristfeuchthorn ridge",
            "Kienberg\nRidge\nTrail",
            "Kienberg\r\nRidge\u2028Trail\u2029Loop",
            "Thumsee\tLoop\u0085Kienberg",
            "Ho\u0308llental\u200Bweg",
            "Thumsee/Kienberg/Ristfeucht/Loop",
            "Пут на Љуботен и Њивице",
            "Đường lên Fansipan",
            "Thumsee 🌲 Loop",
            "Thumsee and Höllenbachalm loop",
            "Hans-Ertl-Weg",
            "Wanderweg zum Großen Arber",
            "Wanderparkplatzzufahrtsstraße",
            "Sentiero degli Dei",
            "Chemin des Muletiers de Montmirail",
            "Ścieżka nad Morskie Oko",
            "Őrség–Vendvidék körtúra",
            "Çamlıhemşin Ayder yayla yolu",
            "Тропа к Эльбрусу",
            "Щучье озеро и Жигулёвские горы",
            "Μονοπάτι του Ολύμπου",
            "MOUNT WHITNEY WAY",
            "Mammoth Mountain Meadow Walk",
            "Wall Mill Wood",
            "Il Mulino",
            "富士山吉田ルート"
        )
    }
}
