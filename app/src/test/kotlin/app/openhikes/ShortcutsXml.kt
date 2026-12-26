package app.openhikes

import android.content.Context
import android.content.Intent
import android.util.Xml
import org.xmlpull.v1.XmlPullParser

/** Reads the packaged launcher shortcuts and Assistant capabilities. */
internal object ShortcutsXml {
    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    data class StaticShortcut(
        val id: String,
        val shortLabel: String,
        val longLabel: String,
        val rawTargetPackage: String?,
        val intent: Intent
    )

    fun staticShortcuts(context: Context): List<StaticShortcut> {
        val resources = context.resources
        val parser = resources.getXml(R.xml.shortcuts)
        val shortcuts = mutableListOf<StaticShortcut>()
        var id: String? = null
        var shortLabel = ""
        var longLabel = ""
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when {
                parser.name == "shortcut" -> {
                    id = parser.getAttributeValue(ANDROID_NS, "shortcutId")
                    shortLabel =
                        resources.getString(parser.getAttributeResourceValue(ANDROID_NS, "shortcutShortLabel", 0))
                    longLabel =
                        resources.getString(parser.getAttributeResourceValue(ANDROID_NS, "shortcutLongLabel", 0))
                }
                parser.name == "intent" && parser.depth == SHORTCUT_INTENT_DEPTH && id != null -> {
                    val rawTargetPackage = parser.getAttributeValue(ANDROID_NS, "targetPackage")
                    val intent = Intent.parseIntent(resources, parser, Xml.asAttributeSet(parser))
                    shortcuts += StaticShortcut(checkNotNull(id), shortLabel, longLabel, rawTargetPackage, intent)
                    id = null
                }
            }
        }
        return shortcuts
    }

    /** Each declared Assistant capability's built-in intent name, with its fulfillment URL templates. */
    fun capabilities(context: Context): Map<String, List<String>> {
        val parser = context.resources.getXml(R.xml.shortcuts)
        val capabilities = linkedMapOf<String, MutableList<String>>()
        var current: String? = null
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when {
                parser.eventType == XmlPullParser.START_TAG && parser.name == "capability" -> {
                    current = parser.getAttributeValue(ANDROID_NS, "name")
                    capabilities.getOrPut(checkNotNull(current)) { mutableListOf() }
                }
                parser.eventType == XmlPullParser.START_TAG && parser.name == "url-template" && current != null ->
                    capabilities.getValue(current) += parser.getAttributeValue(ANDROID_NS, "value")
                parser.eventType == XmlPullParser.END_TAG && parser.name == "capability" -> current = null
            }
        }
        return capabilities
    }

    private const val SHORTCUT_INTENT_DEPTH = 3
}
