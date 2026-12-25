package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import java.lang.reflect.Proxy
import org.maplibre.compose.sources.VectorTileProvider

private const val STYLE = "org.maplibre.compose.style"

internal class TestVectorSource(val id: String, val provider: VectorTileProvider)

/**
 * The tile providers of the sources [content] adds to a map's style. MapLibre Compose composes a
 * style only for a map with an engine, so this calls its composition directly, over a style that
 * holds nothing; it is internal to the library, hence by name.
 */
internal fun ComposeContentTestRule.vectorSourcesOf(content: @Composable () -> Unit): () -> List<TestVectorSource> {
    val binding = Class.forName("$STYLE.StyleBinding")
    val emptyStyle = Proxy.newProxyInstance(binding.classLoader, arrayOf(binding)) { _, method, _ ->
        when (method.name) {
            "isLoaded" -> true
            "getBaseSources" -> emptyMap<String, Any>()
            "getBaseLayers" -> emptyList<Any>()
            "getAnimatorDurationScale" -> 1f
            else -> null
        }
    }
    val compose = Class.forName("$STYLE.RememberStyleCompositionKt").declaredMethods
        .single { it.name == "rememberStyleComposition" }
    val ignoreRevision: suspend (Any, Any) -> Unit = { _, _ -> }
    var style: State<*>? = null
    setContent {
        style = compose.invoke(
            null, content, emptyStyle, emptySet<String>(), emptySet<String>(),
            currentCompositionLocalContext, ignoreRevision, currentComposer, 0, 0
        ) as State<*>
    }
    return {
        waitForIdle()
        val snapshot = checkNotNull(style?.value) { "The style was not composed" }
        snapshot.read<List<Any>>("getSources")
            .filter { it.javaClass.simpleName == "CustomVector" }
            .map { TestVectorSource(it.read("getId"), it.read("getProvider")) }
    }
}

@Suppress("UNCHECKED_CAST")
private fun <T> Any.read(getter: String): T = javaClass.getMethod(getter).invoke(this) as T
