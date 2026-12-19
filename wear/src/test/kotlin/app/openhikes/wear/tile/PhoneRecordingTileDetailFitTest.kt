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
 * keeps a trail's name, the whole line fits its two lines, broken only between words, on every
 * watch of the screenshot matrix and in every language the app ships. The estimate it decides on
 * is never narrower than the text it estimates.
 *
 * The measure is Body Small as ProtoLayout draws it (12 sp, weight 500, tracking 0.4 sp) in the
 * Roboto these tests have, drawn 3.5% wider for Roboto Flex at width 110, which the tile asks for
 * and runs that much wider (measured once from the screenshot renderer's font), in the main slot's
 * width: the screen less the primary layout's 7.1% side margins.
 */
// Native graphics measures real glyphs and breaks lines as the watch does.
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-watch-xhdpi")
class PhoneRecordingTileDetailFitTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun everyLineTheTileKeepsANameInFitsWhole() {
        val misfits = SHIPPED_LOCALES.flatMap { tag ->
            SCREENS.flatMap { screen ->
                val resources = configured(Locale.forLanguageTag(tag), screen.fontScale).resources
                NAMES.flatMap { name -> lines(resources, name) }
                    .map { (detail, trail) -> TileDetailLine.text(detail, trail, screen) }
                    .filter { it.contains(TileDetailLine.SEPARATOR) }
                    .filterNot { fitsWhole(it, screen) }
                    .map { "“$it” in $tag on $screen" }
            }
        }

        assertThat(misfits).isEmpty()
    }

    @Test
    fun theEstimateIsNeverNarrowerThanTheText() {
        val words = NAMES.flatMap { it.split(' ') } +
            SHIPPED_LOCALES.flatMap { tag ->
                lines(configured(Locale.forLanguageTag(tag), 1f).resources, "x")
                    .flatMap { (detail, trail) -> (detail + TileDetailLine.SEPARATOR + trail).split(' ') }
            }
        val narrower = SCREENS.flatMap { screen ->
            words.distinct()
                .filter { TileDetailLine.widthDp(it, screen) < measuredDp(it, screen) }
                .map { "“$it” on $screen: ${TileDetailLine.widthDp(it, screen)} < ${measuredDp(it, screen)} dp" }
        }

        assertThat(narrower).isEmpty()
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

    /** Whether [line] lays out in the tile's lines, every break between words or after a dash. */
    private fun fitsWhole(line: String, screen: TileScreen): Boolean {
        val layout = StaticLayout.Builder.obtain(line, 0, line.length, paint(screen), px(slotDp(screen)).toInt())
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

    private fun measuredDp(text: String, screen: TileScreen): Float = paint(screen).measureText(text) / px(1f)

    private fun paint(screen: TileScreen) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, BODY_SMALL_WEIGHT, false)
        textSize = px(BODY_SMALL_SP * screen.fontScale)
        letterSpacing = BODY_SMALL_TRACKING_SP / BODY_SMALL_SP
        textScaleX = ROBOTO_FLEX_WIDTH_110
    }

    private fun slotDp(screen: TileScreen) = screen.widthDp * (1f - 2 * PRIMARY_LAYOUT_SIDE_MARGIN)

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
        const val BODY_SMALL_SP = 12f
        const val BODY_SMALL_TRACKING_SP = 0.4f
        const val BODY_SMALL_WEIGHT = 500
        const val PRIMARY_LAYOUT_SIDE_MARGIN = 0.071f

        /** How much wider Roboto Flex at width 110 sets the corpus than the Roboto these tests have. */
        const val ROBOTO_FLEX_WIDTH_110 = 1.035f

        /** `WatchScreenshotFixtures`' walk. */
        const val FIXTURE_NAME = "Kienbergklamm to Thumsee"
        const val FIXTURE_METERS = 5_230.0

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
            "pt-PT"
        )

        /** Trail names short and long, with capitals, compounds, dashes, and the scripts of those languages. */
        val NAMES = listOf(
            FIXTURE_NAME,
            "Thumsee Loop",
            "Rinnkendlsteig",
            "Kienbergklamm and Ristfeuchthorn ridge",
            "Kienbergklamm and Ristfeuchthorn ridges",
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
