package app.openhikes.core.testing

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** The locale tags in the phone app's catalog, which the watch app shares. */
fun declaredAppLocaleTags(): List<String> {
    val root = generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile && File(it, "app").isDirectory }
    val config = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(File(root, "app/src/main/res/xml/locales_config.xml"))
    val nodes = config.getElementsByTagName("locale")
    return (0 until nodes.length).map { (nodes.item(it) as Element).getAttribute("android:name") }
}
