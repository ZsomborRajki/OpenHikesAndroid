package app.openhikes.core.map

import app.openhikes.core.common.glyph.GlyphRange
import app.openhikes.core.common.glyph.GlyphSdf
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.compose.resource.MapResourceLoad
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OpenHikesGlyphResourceProviderTest {
    private val rasterizer = AndroidGlyphRasterizer()

    @Test
    fun drawsLatinGreekAndCyrillicLettersFromThePhonesFont() {
        for (codePoint in listOf('A'.code, 'ü'.code, 'Ω'.code, 'Ж'.code, 'ő'.code)) {
            val glyph = checkNotNull(rasterizer.rasterize(OpenHikesGlyphFace.REGULAR, codePoint)) {
                "No glyph for U+${Integer.toHexString(codePoint).uppercase()}"
            }
            assertThat(glyph.width).isGreaterThan(4)
            assertThat(glyph.height).isGreaterThan(8)
            assertThat(glyph.advance).isGreaterThan(glyph.width / 2)
            assertThat(glyph.bitmap.size)
                .isEqualTo((glyph.width + 2 * GlyphRange.BUFFER) * (glyph.height + 2 * GlyphRange.BUFFER))
            // The letter's ink is inside the edge somewhere, and the margin's corner is outside.
            assertThat(glyph.bitmap.maxOf { it.toInt() and 0xFF }).isGreaterThan(GlyphSdf.EDGE_VALUE)
            assertThat(glyph.bitmap.first().toInt() and 0xFF).isLessThan(GlyphSdf.EDGE_VALUE)
        }
    }

    @Test
    fun aCapitalStandsOnTheBaselineAsMapLibreMeasuresIt() {
        val capital = checkNotNull(rasterizer.rasterize(OpenHikesGlyphFace.REGULAR, 'H'.code))
        val lower = checkNotNull(rasterizer.rasterize(OpenHikesGlyphFace.REGULAR, 'x'.code))

        // A capital rises about seven tenths of the 24-pixel em above the baseline.
        assertThat(capital.top + GlyphRange.BASELINE_FROM_LINE_TOP).isIn(14..20)
        // A lower-case x rises less, so its ink starts further down.
        assertThat(lower.top).isLessThan(capital.top)
    }

    @Test
    fun aSpaceAdvancesWithoutInkAndControlsAreLeftOut() {
        val space = checkNotNull(rasterizer.rasterize(OpenHikesGlyphFace.REGULAR, ' '.code))

        assertThat(space.bitmap).isEmpty()
        assertThat(space.advance).isGreaterThan(0)
        assertThat(rasterizer.rasterize(OpenHikesGlyphFace.REGULAR, '\n'.code)).isNull()
        assertThat(rasterizer.rasterize(OpenHikesGlyphFace.ITALIC, 0xD800)).isNull()
    }

    @Test
    fun answersOnlyItsOwnGlyphUrlsAndDrawsEachSheetOnce() = runTest {
        val drawn = AtomicInteger()
        val provider = OpenHikesGlyphResourceProvider(
            rasterizer = { _, codePoint ->
                drawn.incrementAndGet()
                GlyphRange.Glyph(codePoint, 0, 0, 0, 0, advance = 6, bitmap = ByteArray(0))
            },
            defaultDispatcher = StandardTestDispatcher(testScheduler)
        )
        val url = "openhikes-glyphs://v1/OpenHikes%20Sans%20Italic/1024-1279.pbf"

        val first = provider.loadUrl(url)
        val second = provider.loadUrl(url)

        assertThat(first).isInstanceOf(MapResourceLoad.Bytes::class.java)
        assertThat((second as MapResourceLoad.Bytes).bytes).isEqualTo((first as MapResourceLoad.Bytes).bytes)
        assertThat(drawn.get()).isEqualTo(GlyphRange.SIZE)
        assertThat(String(first.bytes, Charsets.ISO_8859_1)).contains("OpenHikes Sans Italic")
        assertThat(provider.loadUrl("openhikes-glyphs://v1/Noto%20Sans/0-255.pbf"))
            .isInstanceOf(MapResourceLoad.NoContent::class.java)
        assertThat(provider.loadUrl("openhikes-glyphs://v0/OpenHikes%20Sans%20Regular/0-255.pbf"))
            .isInstanceOf(MapResourceLoad.NoContent::class.java)
        assertThat(provider.loadUrl("openhikes-glyphs://v1/OpenHikes%20Sans%20Regular/0-511.pbf"))
            .isInstanceOf(MapResourceLoad.NoContent::class.java)
        assertThat(OpenHikesGlyphs.accepts("https://fonts.example.org/x/0-255.pbf")).isFalse()
    }
}
