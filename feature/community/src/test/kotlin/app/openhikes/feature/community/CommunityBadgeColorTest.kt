package app.openhikes.feature.community

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.openhikes.core.designsystem.theme.OpenHikesDarkColorScheme
import app.openhikes.core.designsystem.theme.OpenHikesLightColorScheme
import app.openhikes.core.model.RouteTint
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class CommunityBadgeColorTest {
    @Test
    fun activeAndSavedBadgesHaveEnoughContrastForSmallTypeOnEveryRouteColor() {
        for (scheme in listOf(OpenHikesLightColorScheme, OpenHikesDarkColorScheme)) {
            for (hex in RouteTint.palette) {
                val tint = parseHexColorOrDefault(hex, Color.Transparent)
                val saved = savedBadgeBackground(tint, scheme.surfaceContainerLow)
                for (ground in listOf(tint, saved)) {
                    val text = badgeTextColor(ground).luminance()
                    val background = ground.luminance()
                    val contrast = (maxOf(text, background) + 0.05f) / (minOf(text, background) + 0.05f)
                    assertWithMessage("Route $hex on $ground").that(contrast).isAtLeast(4.5f)
                }
            }
        }
    }
}
