package app.openhikes.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.Project
import org.w3c.dom.Element

/**
 * Android chooses a preferred language using the APK's resources, including translations from its
 * libraries. Both apps package only the locales the phone exposes in Android's per-app language
 * setting, so a library translation cannot take precedence over a language either app ships.
 */
internal fun Project.configureShippedLocaleFilters(application: ApplicationExtension) {
    val config = layout.settingsDirectory.file("app/src/main/res/xml/locales_config.xml")
    val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder()
        .parse(providers.fileContents(config).asBytes.get().inputStream())
    val nodes = document.getElementsByTagName("locale")
    check(nodes.length > 0) { "${config.asFile} lists no locale" }
    application.androidResources.localeFilters += (0 until nodes.length).map {
        val tag = (nodes.item(it) as Element).getAttributeNS("http://schemas.android.com/apk/res/android", "name")
        val locale = Locale.Builder().setLanguageTag(tag).build()
        check(locale.language.isNotEmpty()) { "Missing language in locale tag '$tag' in ${config.asFile}" }
        when {
            locale.script.isNotEmpty() || locale.variant.isNotEmpty() -> "b+${tag.replace('-', '+')}"
            locale.country.isNotEmpty() -> "${locale.language}-r${locale.country}"
            else -> locale.language
        }
    }
}
