package app.openhikes.core.map

import androidx.compose.ui.graphics.toArgb
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.RouteTint
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.releasetest.AppMapLook
import app.openhikes.releasetest.AppTestTags
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.lang.reflect.Modifier
import org.junit.Test

/**
 * The minified release journey (`:releasetest`) carries copies of the app's test tags and map
 * look, since none of the app's classes may be on its classpath. A copy that drifts from the app
 * would fail only on the device, as a timeout; this fails at unit-test time instead.
 */
class ReleaseJourneyContractTest {
    @Test
    fun everyTagTheJourneyUsesEqualsTheAppsTagOfTheSameName() {
        val copies = AppTestTags::class.java.declaredFields.filter { field ->
            Modifier.isStatic(field.modifiers) && field.type == String::class.java
        }
        assertThat(copies).isNotEmpty()
        for (copy in copies) {
            val appTag = runCatching { OpenHikesTestTags::class.java.getField(copy.name).get(null) }.getOrNull()
            assertWithMessage("OpenHikesTestTags.${copy.name}").that(appTag).isEqualTo(copy.get(null))
        }
    }

    @Test
    fun theJourneysMapBackgroundIsTheDefaultStylesBackground() {
        val paletteId = checkNotNull(MapStyleCatalog.default.vectorPalette) { "The default style has no palette" }
        val background = openHikesVectorPaletteFor(paletteId).water.toArgb() and RGB

        assertThat(AppMapLook.DEFAULT_STYLE_BACKGROUND_RGB).isEqualTo(background)
    }

    @Test
    fun theJourneysHikeLineColorsAreTheAppsRouteTints() {
        val tints = RouteTint.palette.map { hex -> hex.removePrefix("#").toInt(radix = 16) }

        assertThat(AppMapLook.HIKE_LINE_PALETTE_RGB).containsExactlyElementsIn(tints).inOrder()
    }

    private companion object {
        const val RGB = 0xFFFFFF
    }
}
