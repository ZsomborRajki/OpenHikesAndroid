package app.openhikes.core.location

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import android.speech.tts.TextToSpeech
import java.util.Locale

internal fun interface AppLocaleProvider {
    fun preferredLocales(): List<Locale>
}

internal class AndroidAppLocaleProvider(private val context: Context) : AppLocaleProvider {
    override fun preferredLocales(): List<Locale> {
        val perApp = runCatching {
            context.getSystemService(LocaleManager::class.java)?.applicationLocales
        }.getOrNull()
        val configLocales = context.resources.configuration.locales
        return when {
            perApp != null && !perApp.isEmpty -> perApp.toList()
            !configLocales.isEmpty -> configLocales.toList()
            else -> listOf(Locale.getDefault())
        }
    }
}

internal data class AppSpeechTarget(val preferredVoiceLocale: Locale, val stringCatalogLocale: Locale)

internal data class ResolvedSpeechLanguage(
    val voiceLocale: Locale,
    val stringCatalogLocale: Locale,
    val measureLocale: Locale
)

/**
 * Resolves OpenHikes's effective catalog language from the app's active locale list and pairs it
 * with a matching installed TTS voice so spoken text, distance units, and voice always agree.
 */
internal object JunctionSpeechLocaleSelector {
    val SUPPORTED_LOCALE_TAGS: List<String> = listOf(
        "en-US",
        "de",
        "fr",
        "es",
        "it",
        "ru",
        "pl",
        "uk",
        "ro",
        "nl",
        "hr",
        "tr",
        "el",
        "hu",
        "cs",
        "pt-BR",
        "pt-PT",
        "sv",
        "ja"
    )

    private const val SCORE_EXACT_VARIANT = 4
    private const val SCORE_EXACT_COUNTRY = 3
    private const val SCORE_CATALOG_COUNTRY = 2
    private const val SCORE_SAME_LANGUAGE = 1

    private val enUsLocale: Locale = Locale.forLanguageTag("en-US")
    private val ptBrLocale: Locale = Locale.forLanguageTag("pt-BR")
    private val ptPtLocale: Locale = Locale.forLanguageTag("pt-PT")
    private val singleVariantLanguages: Set<String> = setOf(
        "de",
        "fr",
        "es",
        "it",
        "ru",
        "pl",
        "uk",
        "ro",
        "nl",
        "hr",
        "tr",
        "el",
        "hu",
        "cs",
        "sv",
        "ja"
    )

    fun resolveAppTarget(preferredLocales: List<Locale>): AppSpeechTarget {
        for (candidate in preferredLocales) {
            val catalogLocale = catalogLocaleFor(candidate)
            if (catalogLocale != null) {
                return AppSpeechTarget(preferredVoiceLocale = candidate, stringCatalogLocale = catalogLocale)
            }
        }
        return AppSpeechTarget(preferredVoiceLocale = enUsLocale, stringCatalogLocale = enUsLocale)
    }

    fun resolveAppTarget(context: Context): AppSpeechTarget =
        resolveAppTarget(AndroidAppLocaleProvider(context).preferredLocales())

    fun selectBackendVoice(engine: JunctionSpeechBackend, target: AppSpeechTarget): ResolvedSpeechLanguage? {
        val targetLang = canonicalLanguage(target.stringCatalogLocale)
        val allVoices = runCatching { engine.availableVoices() }.getOrDefault(emptySet())
        return if (allVoices.isNotEmpty()) {
            selectFromVoices(engine, allVoices, target, targetLang)
        } else {
            selectByLanguage(engine, target, targetLang)
        }
    }

    private fun selectByLanguage(
        engine: JunctionSpeechBackend,
        target: AppSpeechTarget,
        targetLang: String
    ): ResolvedSpeechLanguage? {
        val candidates = listOf(
            target.preferredVoiceLocale,
            target.stringCatalogLocale,
            Locale.forLanguageTag(targetLang)
        ).distinct()
        for (candidate in candidates) {
            if (canonicalLanguage(candidate) != targetLang) continue
            val available = engine.isLanguageAvailable(candidate) >= TextToSpeech.LANG_AVAILABLE
            val applied = available && engine.setLanguage(candidate) >= TextToSpeech.LANG_AVAILABLE
            if (applied) {
                val catalogLocale = catalogLocaleFor(candidate) ?: target.stringCatalogLocale
                val measureLocale = candidate.takeIf { it.country.isNotEmpty() } ?: catalogLocale
                return ResolvedSpeechLanguage(
                    voiceLocale = candidate,
                    stringCatalogLocale = catalogLocale,
                    measureLocale = measureLocale
                )
            }
        }
        return null
    }

    private fun selectFromVoices(
        engine: JunctionSpeechBackend,
        allVoices: Set<JunctionSpeechVoice>,
        target: AppSpeechTarget,
        targetLang: String
    ): ResolvedSpeechLanguage? {
        val installed = allVoices
            .filter { it.isInstalled && canonicalLanguage(it.locale) == targetLang }
            .sortedWith(voicePreferenceComparator(target))
        for (voice in installed) {
            val available = engine.isLanguageAvailable(voice.locale) >= TextToSpeech.LANG_AVAILABLE
            if (available && engine.setVoice(voice) == TextToSpeech.SUCCESS) {
                val catalogLocale = catalogLocaleFor(voice.locale) ?: target.stringCatalogLocale
                val measureLocale = voice.locale.takeIf { it.country.isNotEmpty() }
                    ?: target.preferredVoiceLocale.takeIf { it.country.isNotEmpty() }
                    ?: catalogLocale
                return ResolvedSpeechLanguage(
                    voiceLocale = voice.locale,
                    stringCatalogLocale = catalogLocale,
                    measureLocale = measureLocale
                )
            }
        }
        return null
    }

    private fun voicePreferenceComparator(target: AppSpeechTarget): Comparator<JunctionSpeechVoice> =
        compareBy<JunctionSpeechVoice>(
            { it.isNetworkConnectionRequired },
            { -localeMatchScore(it.locale, target) },
            { -it.quality },
            { it.latency },
            { it.name }
        )

    private fun localeMatchScore(voiceLocale: Locale, target: AppSpeechTarget): Int {
        val preferred = target.preferredVoiceLocale
        val catalog = target.stringCatalogLocale
        return when {
            voiceLocale.country.equals(preferred.country, ignoreCase = true) &&
                preferred.country.isNotEmpty() &&
                voiceLocale.variant.equals(preferred.variant, ignoreCase = true) -> SCORE_EXACT_VARIANT
            voiceLocale.country.equals(preferred.country, ignoreCase = true) &&
                preferred.country.isNotEmpty() -> SCORE_EXACT_COUNTRY
            voiceLocale.country.equals(catalog.country, ignoreCase = true) &&
                catalog.country.isNotEmpty() -> SCORE_CATALOG_COUNTRY
            else -> SCORE_SAME_LANGUAGE
        }
    }

    private fun catalogLocaleFor(locale: Locale): Locale? = when (val lang = canonicalLanguage(locale)) {
        "en" -> enUsLocale
        "pt" -> if (locale.country.equals("BR", ignoreCase = true)) ptBrLocale else ptPtLocale
        in singleVariantLanguages -> Locale.forLanguageTag(lang)
        else -> null
    }

    private fun canonicalLanguage(locale: Locale): String = when (val raw = locale.language.lowercase(Locale.ROOT)) {
        "iw" -> "he"
        "in" -> "id"
        "ji" -> "yi"
        else -> raw
    }
}

private fun LocaleList.toList(): List<Locale> = (0 until size()).map { get(it) }
