package app.openhikes.wear.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.wear.compose.material3.ColorScheme
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.pow
import org.junit.Test

/**
 * The watch's pine scheme: text on every container it pairs with keeps WCAG AA, its outline stands
 * out from the watch's black, and no role is left to Material's default purple-grey.
 */
class PineWatchColorSchemeTest {
    @Test
    fun everyContentColorMeetsWcagAaOnItsContainer() {
        val failures = PAIRS.mapNotNull { (container, content) ->
            val ratio = contrast(container.of(PineWatchColorScheme), content.of(PineWatchColorScheme))
            "${content.name} on ${container.name}: $ratio".takeIf { ratio < BODY_TEXT }
        }

        assertThat(failures).isEmpty()
    }

    @Test
    fun theOutlineStandsOutFromTheWatchsBlack() {
        val black = PineWatchColorScheme.background

        assertThat(black.toArgb()).isEqualTo(0xFF000000.toInt())
        assertThat(contrast(black, PineWatchColorScheme.outline)).isAtLeast(UI_COMPONENT)
    }

    @Test
    fun noRoleIsLeftToMaterialsDefault() {
        val material = ColorScheme()
        val defaults = ROLES
            .filterNot { it.name in SHARED_WITH_MATERIAL }
            .filter { it.of(PineWatchColorScheme) == it.of(material) }
            .map { it.name }

        assertThat(defaults).isEmpty()
    }

    @Test
    fun everyRoleTakesTheWatchsPalette() {
        for (role in ROLES) {
            assertWithMessage(role.name).that(role.of(PineWatchColorScheme).toArgb()).isEqualTo(role.palette)
        }
    }

    /** WCAG 2's contrast ratio between two opaque colors. */
    private fun contrast(a: Color, b: Color): Double {
        val lighter = maxOf(luminance(a), luminance(b))
        val darker = minOf(luminance(a), luminance(b))
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun luminance(color: Color): Double {
        fun linear(channel: Float): Double =
            if (channel <= 0.04045f) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
        return 0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)
    }

    private class Role(val name: String, val palette: Int, val of: (ColorScheme) -> Color)

    private companion object {
        /** WCAG AA for body text, which every watch text is held to. */
        const val BODY_TEXT = 4.5

        /** WCAG AA for a component's edge against what is around it. */
        const val UI_COMPONENT = 3.0

        val PRIMARY = Role("primary", PineWatchPalette.PRIMARY) { it.primary }
        val PRIMARY_DIM = Role("primaryDim", PineWatchPalette.PRIMARY_DIM) { it.primaryDim }
        val PRIMARY_CONTAINER = Role("primaryContainer", PineWatchPalette.PRIMARY_CONTAINER) { it.primaryContainer }
        val ON_PRIMARY = Role("onPrimary", PineWatchPalette.ON_PRIMARY) { it.onPrimary }
        val ON_PRIMARY_CONTAINER =
            Role("onPrimaryContainer", PineWatchPalette.ON_PRIMARY_CONTAINER) { it.onPrimaryContainer }
        val SECONDARY = Role("secondary", PineWatchPalette.SECONDARY) { it.secondary }
        val SECONDARY_DIM = Role("secondaryDim", PineWatchPalette.SECONDARY_DIM) { it.secondaryDim }
        val SECONDARY_CONTAINER =
            Role("secondaryContainer", PineWatchPalette.SECONDARY_CONTAINER) { it.secondaryContainer }
        val ON_SECONDARY = Role("onSecondary", PineWatchPalette.ON_SECONDARY) { it.onSecondary }
        val ON_SECONDARY_CONTAINER =
            Role("onSecondaryContainer", PineWatchPalette.ON_SECONDARY_CONTAINER) { it.onSecondaryContainer }
        val TERTIARY = Role("tertiary", PineWatchPalette.TERTIARY) { it.tertiary }
        val TERTIARY_DIM = Role("tertiaryDim", PineWatchPalette.TERTIARY_DIM) { it.tertiaryDim }
        val TERTIARY_CONTAINER = Role("tertiaryContainer", PineWatchPalette.TERTIARY_CONTAINER) { it.tertiaryContainer }
        val ON_TERTIARY = Role("onTertiary", PineWatchPalette.ON_TERTIARY) { it.onTertiary }
        val ON_TERTIARY_CONTAINER =
            Role("onTertiaryContainer", PineWatchPalette.ON_TERTIARY_CONTAINER) { it.onTertiaryContainer }
        val SURFACE_CONTAINER_LOW =
            Role("surfaceContainerLow", PineWatchPalette.SURFACE_CONTAINER_LOW) { it.surfaceContainerLow }
        val SURFACE_CONTAINER = Role("surfaceContainer", PineWatchPalette.SURFACE_CONTAINER) { it.surfaceContainer }
        val SURFACE_CONTAINER_HIGH =
            Role("surfaceContainerHigh", PineWatchPalette.SURFACE_CONTAINER_HIGH) { it.surfaceContainerHigh }
        val ON_SURFACE = Role("onSurface", PineWatchPalette.ON_SURFACE) { it.onSurface }
        val ON_SURFACE_VARIANT = Role("onSurfaceVariant", PineWatchPalette.ON_SURFACE_VARIANT) { it.onSurfaceVariant }
        val OUTLINE = Role("outline", PineWatchPalette.OUTLINE) { it.outline }
        val OUTLINE_VARIANT = Role("outlineVariant", PineWatchPalette.OUTLINE_VARIANT) { it.outlineVariant }
        val BACKGROUND = Role("background", PineWatchPalette.BACKGROUND) { it.background }
        val ON_BACKGROUND = Role("onBackground", PineWatchPalette.ON_BACKGROUND) { it.onBackground }
        val ERROR = Role("error", PineWatchPalette.ERROR) { it.error }
        val ERROR_DIM = Role("errorDim", PineWatchPalette.ERROR_DIM) { it.errorDim }
        val ERROR_CONTAINER = Role("errorContainer", PineWatchPalette.ERROR_CONTAINER) { it.errorContainer }
        val ON_ERROR = Role("onError", PineWatchPalette.ON_ERROR) { it.onError }
        val ON_ERROR_CONTAINER = Role("onErrorContainer", PineWatchPalette.ON_ERROR_CONTAINER) { it.onErrorContainer }

        val ROLES = listOf(
            PRIMARY, PRIMARY_DIM, PRIMARY_CONTAINER, ON_PRIMARY, ON_PRIMARY_CONTAINER,
            SECONDARY, SECONDARY_DIM, SECONDARY_CONTAINER, ON_SECONDARY, ON_SECONDARY_CONTAINER,
            TERTIARY, TERTIARY_DIM, TERTIARY_CONTAINER, ON_TERTIARY, ON_TERTIARY_CONTAINER,
            SURFACE_CONTAINER_LOW, SURFACE_CONTAINER, SURFACE_CONTAINER_HIGH, ON_SURFACE, ON_SURFACE_VARIANT,
            OUTLINE, OUTLINE_VARIANT, BACKGROUND, ON_BACKGROUND,
            ERROR, ERROR_DIM, ERROR_CONTAINER, ON_ERROR, ON_ERROR_CONTAINER
        )

        /**
         * Roles the pine palette shares with Material's defaults: the watch's black and white, and
         * Material's baseline error, which the phone's theme keeps too.
         */
        val SHARED_WITH_MATERIAL =
            setOf("background", "onBackground", "error", "errorDim", "errorContainer", "onError", "onErrorContainer")

        /**
         * Each container with the colors Wear Material 3 draws text or icons in on it: the black
         * behind every screen and the tile, each filled color with its content, and the tonal
         * surfaces (tonal and outlined buttons, cards, Stop) with their labels, secondary labels,
         * icons and card subtitles.
         */
        val PAIRS: List<Pair<Role, Role>> =
            listOf(
                ON_BACKGROUND, PRIMARY, PRIMARY_DIM, SECONDARY, SECONDARY_DIM, TERTIARY, TERTIARY_DIM,
                ON_SURFACE, ON_SURFACE_VARIANT, ERROR, ERROR_DIM
            ).map { BACKGROUND to it } +
                listOf(
                    PRIMARY to ON_PRIMARY,
                    PRIMARY_DIM to ON_PRIMARY,
                    PRIMARY_CONTAINER to ON_PRIMARY_CONTAINER,
                    SECONDARY to ON_SECONDARY,
                    SECONDARY_DIM to ON_SECONDARY,
                    SECONDARY_CONTAINER to ON_SECONDARY_CONTAINER,
                    TERTIARY to ON_TERTIARY,
                    TERTIARY_DIM to ON_TERTIARY,
                    TERTIARY_CONTAINER to ON_TERTIARY_CONTAINER,
                    ERROR to ON_ERROR,
                    ERROR_DIM to ON_ERROR,
                    ERROR_CONTAINER to ON_ERROR_CONTAINER
                ) +
                listOf(SURFACE_CONTAINER_LOW, SURFACE_CONTAINER, SURFACE_CONTAINER_HIGH).flatMap { surface ->
                    listOf(ON_SURFACE, ON_SURFACE_VARIANT, PRIMARY, SECONDARY, TERTIARY).map { surface to it }
                }
    }
}
