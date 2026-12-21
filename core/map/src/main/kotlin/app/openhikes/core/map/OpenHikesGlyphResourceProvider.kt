package app.openhikes.core.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.glyph.GlyphRange
import app.openhikes.core.common.glyph.GlyphSdf
import java.net.URLDecoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.maplibre.compose.resource.MapResourceLoad
import org.maplibre.compose.resource.MapResourceLoadRequest
import org.maplibre.compose.resource.MapResourceProvider
import org.maplibre.compose.resource.MapResourceRequest
import org.maplibre.compose.style.BaseStyle

/**
 * The faces the OpenHikes map writes its names in. Each is a font stack MapLibre asks
 * [OpenHikesGlyphResourceProvider] for by [stack], drawn from the phone's own sans-serif.
 */
internal enum class OpenHikesGlyphFace(val stack: String) {
    REGULAR("OpenHikes Sans Regular"),
    MEDIUM("OpenHikes Sans Medium"),
    ITALIC("OpenHikes Sans Italic");

    companion object {
        fun forStack(stack: String): OpenHikesGlyphFace? = entries.firstOrNull { it.stack == stack }
    }
}

/**
 * Where the OpenHikes map's text comes from. MapLibre draws text from glyph sheets it normally
 * fetches from a font server; the OpenHikes styles name none but [GLYPHS_URL], which
 * [OpenHikesGlyphResourceProvider] answers on the phone, so names are written offline, with no
 * third-party font server, in every script the phone's fonts cover: Latin, Greek and Cyrillic on
 * every Android phone.
 *
 * [VERSION] is part of every glyph URL, so MapLibre's ambient cache never serves glyphs drawn by an
 * older version of the rasterizer.
 */
internal object OpenHikesGlyphs {
    const val SCHEME = "openhikes-glyphs"
    const val VERSION = "v1"
    const val GLYPHS_URL = "$SCHEME://$VERSION/{fontstack}/{range}.pbf"

    private const val SCHEME_PREFIX = "$SCHEME://"
    private const val PATH_PARTS = 3
    private const val PBF_SUFFIX = ".pbf"

    /**
     * The empty style the OpenHikes and raster maps are built on, naming where its glyphs and symbols come
     * from. The OpenHikes layers add every source and layer in composition.
     */
    val baseStyle: BaseStyle = BaseStyle.Json(
        """{"version":8,"name":"OpenHikes","glyphs":"$GLYPHS_URL",""" +
            """"sprite":"${OpenHikesPointSprites.URL}","sources":{},"layers":[]}"""
    )

    fun accepts(url: String): Boolean = url.startsWith(SCHEME_PREFIX, ignoreCase = true)

    /** The face and range a glyph URL asks for, or `null` for one this app never writes. */
    fun parse(url: String): Pair<OpenHikesGlyphFace, GlyphRange>? {
        val parts = url.takeIf(::accepts)?.substring(SCHEME_PREFIX.length)?.split('/')
        val wellFormed = parts != null &&
            parts.size == PATH_PARTS &&
            parts[0] == VERSION &&
            parts[2].endsWith(PBF_SUFFIX)
        if (!wellFormed) return null
        // A stack MapLibre asks for is every font in `text-font`, joined by commas: OpenHikes names one.
        val stack = runCatching { URLDecoder.decode(parts[1].replace("+", "%2B"), Charsets.UTF_8) }.getOrNull()
        val face = stack?.let(OpenHikesGlyphFace::forStack)
        val range = GlyphRange.parse(parts[2].removeSuffix(PBF_SUFFIX))
        return if (face != null && range != null) face to range else null
    }
}

/** Draws one code point's glyph in a face at MapLibre's size, or `null` where no font has it. */
internal fun interface GlyphRasterizer {
    fun rasterize(face: OpenHikesGlyphFace, codePoint: Int): GlyphRange.Glyph?
}

/**
 * Draws glyphs from the phone's sans-serif, as MapLibre Native's own local glyph rasterizer draws
 * CJK on Android: the glyph is drawn with [Paint] at [GlyphRange.FONT_SIZE] pixels and its coverage
 * turned into a signed distance field ([GlyphSdf]). A code point the system font lacks falls back to
 * the phone's other fonts, as all Android text does.
 */
internal class AndroidGlyphRasterizer @Inject constructor() : GlyphRasterizer {
    override fun rasterize(face: OpenHikesGlyphFace, codePoint: Int): GlyphRange.Glyph? {
        val drawable = !Character.isISOControl(codePoint) &&
            Character.getType(codePoint) != Character.SURROGATE.toInt()
        val paint = paintFor(face)
        val text = String(Character.toChars(codePoint)).takeIf { drawable && paint.hasGlyph(it) } ?: return null
        val advance = paint.measureText(text).roundToInt()
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        return if (bounds.isEmpty) {
            GlyphRange.Glyph(codePoint, 0, 0, 0, 0, advance, ByteArray(0))
        } else {
            draw(codePoint, text, paint, bounds, advance)
        }
    }

    private fun draw(codePoint: Int, text: String, paint: Paint, bounds: Rect, advance: Int): GlyphRange.Glyph {
        val buffer = GlyphRange.BUFFER
        val width = bounds.width() + 2 * buffer
        val height = bounds.height() + 2 * buffer
        val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val coverage = try {
            Canvas(bitmap).drawText(text, (buffer - bounds.left).toFloat(), (buffer - bounds.top).toFloat(), paint)
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            ByteArray(pixels.size) { (pixels[it] ushr ALPHA_SHIFT).toByte() }
        } finally {
            bitmap.recycle()
        }
        return GlyphRange.Glyph(
            id = codePoint,
            width = bounds.width(),
            height = bounds.height(),
            left = bounds.left,
            top = GlyphRange.topFromAscent(-bounds.top),
            advance = advance,
            bitmap = GlyphSdf.fromCoverage(coverage, width, height)
        )
    }

    private val paints = ThreadLocal.withInitial { HashMap<OpenHikesGlyphFace, Paint>() }

    private fun paintFor(face: OpenHikesGlyphFace): Paint = checkNotNull(paints.get()).getOrPut(face) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = GlyphRange.FONT_SIZE.toFloat()
            color = Color.WHITE
            typeface = when (face) {
                OpenHikesGlyphFace.REGULAR -> Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                OpenHikesGlyphFace.MEDIUM -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                OpenHikesGlyphFace.ITALIC -> Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC)
            }
        }
    }

    private companion object {
        const val ALPHA_SHIFT = 24
    }
}

/**
 * In-process MapLibre [MapResourceProvider] answering the OpenHikes styles' glyph requests
 * ([OpenHikesGlyphs.GLYPHS_URL]) with glyph sheets drawn on the phone, off MapLibre's render thread
 * on the `@DefaultDispatcher`. The last few sheets drawn are kept, so switching between the
 * OpenHikes styles does not draw them again.
 */
@Singleton
internal class OpenHikesGlyphResourceProvider @Inject constructor(
    private val rasterizer: GlyphRasterizer,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : MapResourceProvider {
    private val lock = Any()
    private val sheets = object : LinkedHashMap<Pair<OpenHikesGlyphFace, GlyphRange>, ByteArray>(
        CACHE_CAPACITY,
        LOAD_FACTOR,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<Pair<OpenHikesGlyphFace, GlyphRange>, ByteArray>?
        ) = size > MAX_CACHED_SHEETS
    }

    override fun accepts(request: MapResourceRequest): Boolean = OpenHikesGlyphs.accepts(request.url)

    override suspend fun load(request: MapResourceLoadRequest): MapResourceLoad = loadUrl(request.url)

    internal suspend fun loadUrl(url: String): MapResourceLoad {
        val key = OpenHikesGlyphs.parse(url) ?: return MapResourceLoad.NoContent()
        val bytes = synchronized(lock) { sheets[key] } ?: draw(key).also { synchronized(lock) { sheets[key] = it } }
        return MapResourceLoad.Bytes(bytes = bytes)
    }

    private suspend fun draw(key: Pair<OpenHikesGlyphFace, GlyphRange>): ByteArray = withContext(defaultDispatcher) {
        val (face, range) = key
        // A sheet MapLibre stops waiting for, as when the style changes, is not drawn to its end.
        val glyphs = range.codePoints.mapNotNull { codePoint ->
            ensureActive()
            rasterizer.rasterize(face, codePoint)
        }
        range.encode(face.stack, glyphs)
    }

    private companion object {
        const val MAX_CACHED_SHEETS = 24
        const val CACHE_CAPACITY = 32
        const val LOAD_FACTOR = 0.75f
    }
}
