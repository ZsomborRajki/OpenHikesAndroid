package app.openhikes.wear.tile

import android.graphics.Typeface
import java.io.File

/**
 * The six faces [TileDetailLine]'s character classes are measured in, for Robolectric's native
 * graphics: Roboto, the default sans-serif these tests have, at Body Small's weight 500 and at 900,
 * which bold text's 800 draws in Roboto, and Rubik and Lato, two wider sans-serif faces standing in
 * for a watch maker's own, at 500 and bold. Robolectric's native runtime carries Rubik and Lato as
 * font files but names no family for them, so they are read from its jar.
 */
internal object TileReferenceFaces {
    val all: Map<String, Typeface> by lazy {
        linkedMapOf(
            "Roboto 500" to Typeface.create(Typeface.DEFAULT, BODY_SMALL_WEIGHT, false),
            "Roboto 900" to Typeface.create(Typeface.DEFAULT, BOLD_TEXT_ROBOTO_WEIGHT, false),
            "Rubik 500" to fromRuntime("Rubik-Medium.ttf"),
            "Rubik 700" to fromRuntime("Rubik-Bold.ttf"),
            "Lato 500" to fromRuntime("Lato-Medium.ttf"),
            "Lato 700" to fromRuntime("Lato-Bold.ttf")
        )
    }

    private fun fromRuntime(name: String): Typeface {
        val font = checkNotNull(javaClass.classLoader?.getResourceAsStream("fonts/$name")) {
            "Robolectric's native runtime no longer carries $name"
        }
        val file = File.createTempFile(name.substringBefore('.'), ".ttf").apply { deleteOnExit() }
        font.use { input -> file.outputStream().use { input.copyTo(it) } }
        return Typeface.createFromFile(file)
    }

    private const val BODY_SMALL_WEIGHT = 500
    private const val BOLD_TEXT_ROBOTO_WEIGHT = 900
}
