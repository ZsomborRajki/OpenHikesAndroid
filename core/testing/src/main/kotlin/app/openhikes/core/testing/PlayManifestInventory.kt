package app.openhikes.core.testing

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * What the Play Console asks about in an app's manifest: the permissions it requests, each
 * foreground service with its types, and every component another app can start or bind.
 *
 * [fromMergedManifest] reads it from the manifest Google Play reads, a release build's merged
 * manifest, libraries' entries included. [fromRecord] reads it from one inventory table of
 * `docs/google-play.md`, the repository's record of what the Play Console is told, so an app module's
 * `GooglePlayRecordTest` fails when the two disagree: a change that adds a permission, a service
 * type or an exported component cannot reach Play without its row, nor leave a row behind.
 *
 * A foreground service is spelled `<component> (<type>, <type>)`, its types sorted.
 */
data class PlayManifestInventory(
    val permissions: Set<String>,
    val foregroundServices: Set<String>,
    val exportedComponents: Set<String>
) {
    /** Each difference from [record], as a line naming what to add to or remove from it. */
    fun differencesFrom(record: PlayManifestInventory): List<String> =
        differences("Permission", permissions, record.permissions) +
            differences("Foreground service", foregroundServices, record.foregroundServices) +
            differences("Exported", exportedComponents, record.exportedComponents)

    companion object {
        const val PERMISSION = "Permission"
        const val FOREGROUND_SERVICE = "Foreground service"
        const val EXPORTED = "Exported"

        /**
         * Set on an application module's `testGooglePlayRecord` task by build-logic's
         * `configureGooglePlayRecordTests`.
         */
        const val RELEASE_MANIFEST_PROPERTY = "openhikes.releaseMergedManifest"
        const val RECORD_PROPERTY = "openhikes.googlePlayRecord"

        private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
        private val PERMISSION_TAGS = setOf("uses-permission", "uses-permission-sdk-23")
        private val COMPONENT_TAGS = setOf("activity", "activity-alias", "service", "receiver", "provider")
        private val CODE = Regex("`([^`]+)`")

        /**
         * How the release manifest of the module under test differs from the record's [section]:
         * empty when every permission, foreground service type and exported component has its row
         * and every row is still in the manifest.
         */
        fun releaseBuildDifferences(section: String): List<String> {
            val record = fileFromProperty(RECORD_PROPERTY)
            return releaseBuildInventory().differencesFrom(fromRecord(record.readText(), section))
        }

        fun releaseBuildInventory(): PlayManifestInventory =
            fromMergedManifest(fileFromProperty(RELEASE_MANIFEST_PROPERTY))

        fun fromMergedManifest(manifest: File): PlayManifestInventory = fromMergedManifest(manifest.readText())

        fun fromMergedManifest(xml: String): PlayManifestInventory {
            val root = DocumentBuilderFactory.newInstance()
                .apply { isNamespaceAware = true }
                .newDocumentBuilder()
                .parse(xml.byteInputStream())
                .documentElement
            val permissions = root.childElements()
                .filter { it.tagName in PERMISSION_TAGS }
                .map { it.androidAttribute("name") }
                .toSet()
            val components = root.childElements()
                .filter { it.tagName == "application" }
                .flatMap { it.childElements() }
                .filter { it.tagName in COMPONENT_TAGS }
            val foregroundServices = components
                .filter { it.tagName == "service" }
                .mapNotNull { service ->
                    val types = service.androidAttribute("foregroundServiceType")
                    if (types.isEmpty()) null else foregroundService(service.androidAttribute("name"), types.split('|'))
                }
                .toSet()
            val exported = components
                .filter { it.isExported() }
                .map { it.androidAttribute("name") }
                .toSet()
            return PlayManifestInventory(permissions, foregroundServices, exported)
        }

        /**
         * The rows between `<!-- inventory:[section] -->` and `<!-- /inventory:[section] -->` in
         * [record]: a table whose first cell is [PERMISSION], [FOREGROUND_SERVICE] or [EXPORTED]
         * and whose second cell names it in backticks (a foreground service's types in backticks
         * after its name).
         *
         * Apart from the header (`Kind`) and the separator, a row that does not read that way fails
         * with the row and what is wrong with it: a Kind spelled otherwise, a Permission or
         * Exported name cell with no backticked name or more than one, or a foreground service with
         * no type. Skipping it instead would report its entry as missing a row it has.
         */
        fun fromRecord(record: String, section: String): PlayManifestInventory {
            val start = "<!-- inventory:$section -->"
            val end = "<!-- /inventory:$section -->"
            require(record.contains(start) && record.contains(end)) {
                "The record has no inventory marked $start … $end"
            }
            val rows = record.substringAfter(start).substringBefore(end).lines()
                .map { it.trim() }
                .filter { it.startsWith("|") }
            val permissions = mutableSetOf<String>()
            val foregroundServices = mutableSetOf<String>()
            val exported = mutableSetOf<String>()
            for (row in rows) {
                val cells = row.trim('|').split('|').map { it.trim() }
                if (cells.first() == HEADER_KIND || cells.all { SEPARATOR_CELL.matches(it) }) continue
                val names = CODE.findAll(cells.getOrElse(1) { "" }).map { it.groupValues[1] }.toList()
                when (cells.first()) {
                    PERMISSION -> permissions += singleName(row, names)
                    EXPORTED -> exported += singleName(row, names)
                    FOREGROUND_SERVICE -> {
                        require(names.size >= 2) {
                            "Inventory row “$row”: a foreground service names its component and then " +
                                "each of its types, each in backticks, but the Name cell holds ${names.size}"
                        }
                        foregroundServices += foregroundService(names.first(), names.drop(1))
                    }
                    else -> throw IllegalArgumentException(
                        "Inventory row “$row”: its Kind is “${cells.first()}”, which is none of " +
                            "$PERMISSION, $FOREGROUND_SERVICE or $EXPORTED"
                    )
                }
            }
            return PlayManifestInventory(permissions, foregroundServices, exported)
        }

        private const val HEADER_KIND = "Kind"
        private val SEPARATOR_CELL = Regex(":?-+:?")

        private fun singleName(row: String, names: List<String>): String {
            require(names.size == 1) {
                "Inventory row “$row”: the Name cell must hold exactly one name in backticks, but it holds " +
                    if (names.isEmpty()) "none" else names.joinToString { "`$it`" }
            }
            return names.single()
        }

        private fun fileFromProperty(property: String): File {
            val path = checkNotNull(System.getProperty(property)) {
                "$property is not set: run this test through Gradle, whose application modules set it"
            }
            return File(path).also { check(it.isFile) { "$property names no file: $path" } }
        }

        private fun foregroundService(name: String, types: List<String>): String =
            "$name (${types.map { it.trim() }.sorted().joinToString()})"

        private fun differences(kind: String, manifest: Set<String>, record: Set<String>): List<String> =
            (manifest - record).sorted().map { "$kind $it is in the release manifest but has no row: add one" } +
                (record - manifest).sorted().map { "$kind $it has a row but is not in the release manifest: remove it" }

        private fun Element.childElements(): List<Element> =
            (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

        private fun Element.androidAttribute(name: String): String = getAttributeNS(ANDROID_NAMESPACE, name)

        /**
         * Exported as Android decides it: `android:exported="true"`, or, with no attribute, an
         * intent filter (the default before Android 12, which a build targeting 31 or later refuses).
         */
        private fun Element.isExported(): Boolean = when (androidAttribute("exported")) {
            "true" -> true
            "false" -> false
            else -> childElements().any { it.tagName == "intent-filter" }
        }
    }
}
