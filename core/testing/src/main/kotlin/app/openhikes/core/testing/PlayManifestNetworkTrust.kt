package app.openhikes.core.testing

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * What `docs/google-play.md` says of the app's network trust, in its *Network hosts* section and,
 * through it, to the Data safety form: every request uses HTTPS, with no cleartext traffic and no
 * network security configuration, so the app trusts Android's own certificate authorities alone.
 *
 * An application module's `GooglePlayRecordTest` holds the release build's merged manifest to it,
 * as it does the record's inventory ([PlayManifestInventory]). Only `benchmarkRelease`, the build
 * the minified release journey drives, declares a network security config
 * (`app/src/benchmarkRelease/AndroidManifest.xml`), for its test certificate; this keeps it there.
 */
object PlayManifestNetworkTrust {
    private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"

    /**
     * How the release manifest of the module under test breaks the record's word, read from the
     * file build-logic's `configureGooglePlayRecordTests` names: empty when it keeps it.
     */
    fun releaseBuildDifferences(): List<String> {
        val path = checkNotNull(System.getProperty(PlayManifestInventory.RELEASE_MANIFEST_PROPERTY)) {
            "${PlayManifestInventory.RELEASE_MANIFEST_PROPERTY} is not set: run this test through Gradle"
        }
        return differences(File(path).readText())
    }

    /** A line for each way [xml]'s application trusts more than Android's own authorities over HTTPS. */
    fun differences(xml: String): List<String> {
        val root = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(xml.byteInputStream())
            .documentElement
        val application = (0 until root.childNodes.length)
            .map { root.childNodes.item(it) }
            .filterIsInstance<Element>()
            .firstOrNull { it.tagName == "application" }
        val config = application?.getAttributeNS(ANDROID_NAMESPACE, "networkSecurityConfig").orEmpty()
        val cleartext = application?.getAttributeNS(ANDROID_NAMESPACE, "usesCleartextTraffic") == "true"
        return listOfNotNull(
            (
                "The release manifest names the network security config $config, but the record says it has " +
                    "none: only benchmarkRelease, the release journey's build, may declare one"
                ).takeIf { config.isNotEmpty() },
            "The release manifest allows cleartext traffic, but the record says every request uses HTTPS"
                .takeIf { cleartext }
        )
    }
}
