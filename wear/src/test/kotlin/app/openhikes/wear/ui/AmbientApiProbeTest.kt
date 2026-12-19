package app.openhikes.wear.ui

import org.junit.Test

class AmbientApiProbeTest {
    @Test
    fun dumpAmbientApi() {
        val pkg = "androidx.wear.compose.foundation"
        val classes = listOf(
            "$pkg.AmbientMode",
            "$pkg.AmbientMode\$Ambient",
            "$pkg.AmbientMode\$Interactive",
            "$pkg.AmbientModeManager",
            "$pkg.AmbientModeManagerKt",
            "$pkg.AmbientModeKt",
            "$pkg.AmbientTickEffectKt",
            "$pkg.LocalAmbientModeManagerKt",
            "$pkg.AmbientLifecycleObserver"
        )
        for (name in classes) {
            try {
                val cls = Class.forName(name)
                println("=== $name ===")
                cls.declaredConstructors.forEach { println("  ctor: $it") }
                cls.declaredMethods.forEach { println("  method: $it") }
                cls.declaredFields.forEach { println("  field: $it") }
            } catch (_: ClassNotFoundException) {
                println("--- NOT FOUND: $name ---")
            }
        }
        // Also scan the jar containing AmbientModeManager for any *Ambient* classes
        val loc = Class.forName("$pkg.AmbientModeManager").protectionDomain?.codeSource?.location!!
        val jar = java.util.jar.JarFile(java.io.File(loc.toURI()))
        println("=== JAR ENTRIES matching Ambient ===")
        jar.entries().asSequence()
            .filter { it.name.contains("Ambient", ignoreCase = true) }
            .forEach { println("  ${it.name}") }
    }
}
