package app.openhikes

import android.app.Application
import android.icu.text.PluralRules
import android.icu.util.ULocale
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.MapNameLanguage
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.util.IllegalFormatException
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import org.xmlpull.v1.XmlPullParser

/**
 * Holds every module's `strings.xml` to the rule the iOS String Catalogs follow: each translatable
 * string has a translation in every locale `locales_config.xml` declares, keeps its placeholders and
 * their types, and each plural carries every category its language needs. The categories come from
 * the ICU plural rules Android itself selects with, which Robolectric supplies.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TranslationCatalogTest {
    private val root = repositoryRoot()
    private val declaredLocales = declaredLocales(File(root, "app/src/main/res/xml/locales_config.xml"))
    private val translatedLocales = declaredLocales - DEVELOPMENT_LOCALE
    private val modules = stringModules(root)

    @Test
    fun appDeclaresItsLocalesToTheSystem() {
        val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        assertWithMessage("AndroidManifest.xml points the per-app language setting at locales_config.xml")
            .that(manifest)
            .contains("android:localeConfig=\"@xml/locales_config\"")
        assertWithMessage("locales_config.xml lists English first, then each translation")
            .that(declaredLocales.firstOrNull())
            .isEqualTo(DEVELOPMENT_LOCALE)
        assertWithMessage("Map label languages match the declared locales")
            .that(MapNameLanguage.APP_LANGUAGES)
            .containsExactlyElementsIn(declaredLocales.map { Locale.forLanguageTag(it).language }.toSet())
        assertWithMessage("modules with strings").that(modules).isNotEmpty()
        val problems = modules.flatMap { module ->
            (module.translations.keys - translatedLocales).map { "${module.path}: values for undeclared locale $it" }
        }
        assertWithMessage(problems.joinToString("\n")).that(problems).isEmpty()
    }

    @Test
    fun androidsPerAppPickerOffersJapanese() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val supported = context.resources.getXml(R.xml.locales_config).use { parser ->
            buildList {
                while (parser.next() != XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType == XmlPullParser.START_TAG && parser.name == "locale") {
                        add(parser.getAttributeValue("http://schemas.android.com/apk/res/android", "name"))
                    }
                }
            }
        }
        assertWithMessage("packaged locales for Android’s per-app language picker")
            .that(supported)
            .containsExactlyElementsIn(declaredLocales)
            .inOrder()
        assertWithMessage("Japanese is offered by the per-app language picker")
            .that(supported)
            .contains("ja")
    }

    @Test
    fun phoneModulesDoNotOverrideEachOthersStrings() {
        val owners = modules.filterNot { it.path == "wear" }
            .flatMap { module -> module.base.keys.map { it to module.path } }
            .groupBy({ it.first }, { it.second })
        val collisions = owners.filterValues { it.size > 1 }
        assertWithMessage("Names merged by Android across phone modules").that(collisions).isEmpty()
    }

    @Test
    fun everyTranslatableStringIsTranslatedIntoEveryDeclaredLocale() {
        val problems = modules.flatMap { module ->
            val wanted = module.base.filterValues { it.translatable }
            translatedLocales.flatMap { locale ->
                val translation = module.translations[locale].orEmpty()
                (wanted.keys - translation.keys).map { "${module.path} [$locale]: $it has no translation" } +
                    (translation.keys - wanted.keys).map { "${module.path} [$locale]: $it is not translatable here" } +
                    translation.values.filter { entry -> entry.forms.values.any { it.isBlank() } }
                        .map { "${module.path} [$locale]: ${it.name} is empty" }
            }
        }
        assertWithMessage(problems.joinToString("\n")).that(problems).isEmpty()
    }

    @Test
    fun translationsKeepEveryPlaceholderAndItsType() {
        val problems = translatedEntries().filter { it.base.formatted }.flatMap { entry ->
            val expected = placeholders(entry.base.forms["other"] ?: entry.base.forms.getValue(STRING_FORM))
            entry.translation.forms.mapNotNull { (form, text) ->
                val where = "${entry.where}${if (entry.base.isPlural) "#$form" else ""}"
                when {
                    placeholders(text) != expected -> "$where keeps ${placeholders(text)}, not $expected, in “$text”"
                    expected.isNotEmpty() && !formats(text, entry.locale, expected) ->
                        "$where is not a valid format string: “$text”"
                    else -> null
                }
            }
        }
        assertWithMessage(problems.joinToString("\n")).that(problems).isEmpty()
    }

    @Test
    fun pluralsCarryEveryCategoryTheirLanguageNeeds() {
        val problems = translatedEntries().filter { it.base.isPlural }.mapNotNull { entry ->
            val needed = PluralRules.forLocale(ULocale.forLanguageTag(entry.locale)).keywords
            val present = entry.translation.forms.keys
            if (present == needed) null else "${entry.where} has ${present.sorted()}, needs ${needed.sorted()}"
        }
        assertWithMessage(problems.joinToString("\n")).that(problems).isEmpty()
    }

    @Test
    fun copyUsesTypographicApostrophesAndQuotes() {
        val problems = modules.flatMap { module ->
            (mapOf(DEVELOPMENT_LOCALE to module.base) + module.translations).flatMap { (locale, entries) ->
                entries.values.flatMap { entry ->
                    entry.forms.values.filter { text -> text.any { it == '\'' || it == '"' } }
                        .map { "${module.path} [$locale]: ${entry.name} uses a straight quote in “$it”" }
                }
            }
        }
        assertWithMessage(problems.joinToString("\n")).that(problems).isEmpty()
    }

    @Test
    fun theMakeATrailShortcutSaysWhatTheHomeChipSays() {
        val app = modules.single { it.path == "app" }
        for ((locale, entries) in app.translations) {
            val chip = entries.text("action_make_trail")
            assertWithMessage("$locale long label").that(entries.text("shortcut_make_trail_long")).isEqualTo(chip)
            // Launchers cut a long label, so the short one may leave out the article.
            assertWithMessage("$locale short label").that(chip.split(" "))
                .containsAtLeastElementsIn(entries.text("shortcut_make_trail_short").split(" "))
        }
    }

    @Test
    fun theTrackChooserCancelsInTheWordTheOtherHikeScreensUse() {
        val hikes = modules.single { it.path == "feature/hikes" }
        for ((locale, entries) in hikes.translations) {
            assertWithMessage(locale).that(entries.text("hikes_track_choice_cancel"))
                .isEqualTo(entries.text("hikes_delete_cancel"))
        }
    }

    @Test
    fun romanianKeepsToTheFormalAddressAndOneWordForPhotos() {
        val problems = translatedEntries().filter { it.locale == "ro" }.flatMap { entry ->
            entry.translation.forms.values.filter(INFORMAL_OR_STRAY_ROMANIAN::containsMatchIn)
                .map { "${entry.where}: “$it”" }
        }
        assertWithMessage(problems.joinToString("\n")).that(problems).isEmpty()
    }

    private fun Map<String, StringEntry>.text(name: String): String = getValue(name).forms.getValue(STRING_FORM)

    private fun translatedEntries(): List<TranslatedEntry> = modules.flatMap { module ->
        module.translations.flatMap { (locale, entries) ->
            entries.values.mapNotNull { translation ->
                module.base[translation.name]?.let { TranslatedEntry(module, locale, it, translation) }
            }
        }
    }

    private data class TranslatedEntry(
        val module: StringModule,
        val locale: String,
        val base: StringEntry,
        val translation: StringEntry
    ) {
        val where: String get() = "${module.path} [$locale]: ${translation.name}"
    }

    private companion object {
        const val DEVELOPMENT_LOCALE = "en-US"
    }
}

private const val STRING_FORM = ""
private val PLACEHOLDER = Regex("""%(?:(\d+)\$)?[-#+ 0,(]*\d*(?:\.\d+)?([a-zA-Z%])""")

/**
 * Words only the informal *tu* takes, commands that open a sentence with it (*Încearcă*, which the
 * app says as *Încercați*), and *fotografie* where the app says *poză*.
 */
private val INFORMAL_OR_STRAY_ROMANIAN = Regex(
    "(?<!\\p{L})(tu|te|îți|ta|tău|tăi|tale|ești|poți|Încearcă|Verifică|Alege|Actualizează|Eliberează|" +
        "Conectează|Renunță|[Ff]otografi(e|i|a|ile|ilor|ei))(?!\\p{L})"
)
private val ESCAPE = Regex("""\\(.)""")

private data class StringEntry(
    val name: String,
    val forms: Map<String, String>,
    val translatable: Boolean,
    val formatted: Boolean,
    val isPlural: Boolean
)

private data class StringModule(
    val path: String,
    val base: Map<String, StringEntry>,
    val translations: Map<String, Map<String, StringEntry>>
)

/** Each placeholder as its argument index and conversion, such as `1s`; `%%` and `%n` take no argument. */
private fun placeholders(text: String): List<String> = PLACEHOLDER.findAll(text)
    .filter { it.groupValues[2] != "%" && it.groupValues[2] != "n" }
    .mapIndexed { position, match -> "${match.groupValues[1].ifEmpty { "${position + 1}" }}${match.groupValues[2]}" }
    .sorted()
    .toList()

private fun formats(text: String, locale: String, placeholders: List<String>): Boolean {
    val conversions = placeholders.associate { it.dropLast(1).toInt() to it.last() }
    val arguments = (1..conversions.keys.max()).map<Int, Any> { index ->
        when (conversions[index]) {
            'd' -> 1
            'f' -> 1.0
            else -> "x"
        }
    }
    return try {
        String.format(Locale.forLanguageTag(locale), text, *arguments.toTypedArray())
        true
    } catch (_: IllegalFormatException) {
        false
    }
}

internal fun repositoryRoot(): File =
    generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

internal fun declaredLocales(config: File): List<String> = parse(config).getElementsByTagName("locale").let { nodes ->
    (0 until nodes.length).map { (nodes.item(it) as Element).getAttribute("android:name") }
}

/** Every module with a `src/main/res/values/strings.xml`, one or two directories below the root. */
private fun stringModules(root: File): List<StringModule> = root.listFiles().orEmpty()
    .filter { it.isDirectory && !it.name.startsWith(".") }
    .flatMap { listOf(it) + it.listFiles().orEmpty().filter { child -> child.isDirectory } }
    .mapNotNull { moduleDir ->
        val res = File(moduleDir, "src/main/res")
        val base = File(res, "values/strings.xml").takeIf { it.isFile } ?: return@mapNotNull null
        val translations = res.listFiles().orEmpty()
            .filter { it.name.startsWith("values-") && File(it, "strings.xml").isFile }
            .associate { it.name.removePrefix("values-").replace("-r", "-") to readStrings(File(it, "strings.xml")) }
        StringModule(moduleDir.relativeTo(root).path, readStrings(base), translations)
    }
    .sortedBy { it.path }

private fun readStrings(file: File): Map<String, StringEntry> {
    val children = parse(file).documentElement.childNodes
    return (0 until children.length).map { children.item(it) }.filterIsInstance<Element>().mapNotNull { element ->
        val forms = when (element.tagName) {
            "string" -> mapOf(STRING_FORM to unescape(element.textContent))
            "plurals" -> element.getElementsByTagName("item").let { items ->
                (0 until items.length).map { items.item(it) as Element }
                    .associate { it.getAttribute("quantity") to unescape(it.textContent) }
            }
            else -> return@mapNotNull null
        }
        StringEntry(
            name = element.getAttribute("name"),
            forms = forms,
            translatable = element.getAttribute("translatable") != "false",
            formatted = element.getAttribute("formatted") != "false",
            isPlural = element.tagName == "plurals"
        )
    }.associateBy { it.name }
}

/** Android's resource escapes, read back to the text a person sees. */
private fun unescape(raw: String): String = ESCAPE.replace(raw) { match ->
    when (val escaped = match.groupValues[1]) {
        "n" -> "\n"
        "t" -> "\t"
        else -> escaped
    }
}

private fun parse(file: File) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
