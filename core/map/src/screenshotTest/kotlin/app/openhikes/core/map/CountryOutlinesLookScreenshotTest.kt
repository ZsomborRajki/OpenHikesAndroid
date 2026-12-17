package app.openhikes.core.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import com.android.tools.screenshot.PreviewTest

/*
 * The Offline Maps country outlines as the map paints them: each state's fill, casing and stroke,
 * from its look, over bands of the map's land, forest and water, with the phone in the opposite
 * theme or the same one. MapLibre itself does not draw in a screenshot test, so the layers are laid
 * down on a canvas in the order MapLibre stacks them. Left to right: listed, downloaded, chosen,
 * chosen and downloaded.
 */

@PreviewTest
@Preview(name = "Country Outlines Light Map Dark Phone", showBackground = true, widthDp = 360, heightDp = 240)
@Composable
fun CountryOutlinesLightMapDarkPhonePreview() {
    CountryOutlinesLook(style = MapStyleCatalog.openHikes, phoneIsDark = true)
}

@PreviewTest
@Preview(name = "Country Outlines Light Map Light Phone", showBackground = true, widthDp = 360, heightDp = 240)
@Composable
fun CountryOutlinesLightMapLightPhonePreview() {
    CountryOutlinesLook(style = MapStyleCatalog.openHikes, phoneIsDark = false)
}

@PreviewTest
@Preview(name = "Country Outlines Dark Map Light Phone", showBackground = true, widthDp = 360, heightDp = 240)
@Composable
fun CountryOutlinesDarkMapLightPhonePreview() {
    CountryOutlinesLook(style = MapStyleCatalog.openHikesDark, phoneIsDark = false)
}

@PreviewTest
@Preview(name = "Country Outlines Dark Map Dark Phone", showBackground = true, widthDp = 360, heightDp = 240)
@Composable
fun CountryOutlinesDarkMapDarkPhonePreview() {
    CountryOutlinesLook(style = MapStyleCatalog.openHikesDark, phoneIsDark = true)
}

@PreviewTest
@Preview(name = "Country Outlines Terrain Map Dark Phone", showBackground = true, widthDp = 360, heightDp = 240)
@Composable
fun CountryOutlinesTerrainMapDarkPhonePreview() {
    CountryOutlinesLook(style = MapStyleCatalog.openHikesTerrain, phoneIsDark = true)
}

@Composable
private fun CountryOutlinesLook(style: MapStyle, phoneIsDark: Boolean) {
    OpenHikesTheme(darkTheme = phoneIsDark, dynamicColor = false) {
        val backdrop = countryOutlineBackdropFor(style)
        val colors = rememberCountryOutlineColors(backdrop)
        val palette = style.vectorPalette?.let(::openHikesVectorPaletteFor) ?: OpenHikesCartoLightPalette
        Canvas(modifier = Modifier.fillMaxSize()) {
            val bands = listOf(palette.earth, palette.forest, palette.water)
            val bandHeight = size.height / bands.size
            bands.forEachIndexed { index, color ->
                drawRect(color, topLeft = Offset(0f, index * bandHeight), size = Size(size.width, bandHeight))
            }
            val slot = size.width / CountryOutlineState.entries.size
            CountryOutlineState.entries.forEachIndexed { index, state ->
                drawCountry(
                    look = countryOutlineStyle(state, colors),
                    left = index * slot + slot * MARGIN,
                    width = slot * (1 - 2 * MARGIN)
                )
            }
        }
    }
}

private fun DrawScope.drawCountry(look: CountryOutlineStyle, left: Float, width: Float) {
    val topLeft = Offset(left, size.height * MARGIN)
    val box = Size(width, size.height * (1 - 2 * MARGIN))
    look.fillColor?.let { drawRect(it, topLeft, box, alpha = look.fillOpacity) }
    drawRect(look.casingColor, topLeft, box, alpha = look.casingOpacity, style = Stroke(look.casingWidthDp.dp.toPx()))
    drawRect(look.strokeColor, topLeft, box, alpha = look.strokeOpacity, style = Stroke(look.strokeWidthDp.dp.toPx()))
}

private const val MARGIN = 0.12f
