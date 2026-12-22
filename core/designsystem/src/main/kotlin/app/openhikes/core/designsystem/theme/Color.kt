package app.openhikes.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// One teal, the color Google Maps gives its buttons, over outdoor-legible stone neutrals and a
// trail-blaze amber tertiary. The dark filled (primary) and tonal (secondaryContainer) pairs are
// Google Maps's own dark values: tones 70 on 10 and 20 on 90 of one palette (HCT hue 212). The
// light pairs are the light tones of that same palette. Every accent role comes from it, with
// wallpaper colors too (see OpenHikesTheme), so a button never stands beside a second accent.
private val TealLightPrimary = Color(0xFF006875)
private val TealLightOnPrimary = Color(0xFFFFFFFF)
private val TealLightPrimaryContainer = Color(0xFF9FEFFF)
private val TealLightOnPrimaryContainer = Color(0xFF002025)
private val TealLightSecondary = Color(0xFF4A6267)
private val TealLightOnSecondary = Color(0xFFFFFFFF)
private val TealLightSecondaryContainer = Color(0xFFBCEBF4)
private val TealLightOnSecondaryContainer = Color(0xFF00363E)

private val BlazeLightTertiary = Color(0xFF9C4410)
private val BlazeLightOnTertiary = Color(0xFFFFFFFF)
private val BlazeLightTertiaryContainer = Color(0xFFFFDBCA)
private val BlazeLightOnTertiaryContainer = Color(0xFF341100)

private val StoneLightBackground = Color(0xFFF6FAF4)
private val StoneLightOnBackground = Color(0xFF171D19)
private val StoneLightSurface = Color(0xFFF6FAF4)
private val StoneLightOnSurface = Color(0xFF171D19)
private val StoneLightSurfaceVariant = Color(0xFFDCE5DC)
private val StoneLightOnSurfaceVariant = Color(0xFF404942)
private val StoneLightOutline = Color(0xFF707971)
private val StoneLightOutlineVariant = Color(0xFFC0C9C0)
private val StoneLightSurfaceContainerLowest = Color(0xFFFFFFFF)
private val StoneLightSurfaceContainerLow = Color(0xFFF0F5EE)
private val StoneLightSurfaceContainer = Color(0xFFEAEFE8)
private val StoneLightSurfaceContainerHigh = Color(0xFFE5EAE3)
private val StoneLightSurfaceContainerHighest = Color(0xFFDFE4DD)

private val TealDarkPrimary = Color(0xFF58B9CA)
private val TealDarkOnPrimary = Color(0xFF002025)
private val TealDarkPrimaryContainer = Color(0xFF004E59)
private val TealDarkOnPrimaryContainer = Color(0xFF9FEFFF)
private val TealDarkSecondary = Color(0xFFB1CBD0)
private val TealDarkOnSecondary = Color(0xFF1C3438)
private val TealDarkSecondaryContainer = Color(0xFF00363E)
private val TealDarkOnSecondaryContainer = Color(0xFF9FEFFF)

// The watch keeps its own copy of the dark blaze and stone roles, which it cannot depend on:
// `PineWatchPalette` in `:wear` repeats the blaze roles below, StoneDarkOnSurfaceVariant and
// StoneDarkOutline, and derives its surfaces from the same neutral palette (HCT hue 160, chroma 6
// and 8). A change to any of them belongs in that copy too. Its pine and moss accents are its own.
private val BlazeDarkTertiary = Color(0xFFFFB690)
private val BlazeDarkOnTertiary = Color(0xFF552100)
private val BlazeDarkTertiaryContainer = Color(0xFF783100)
private val BlazeDarkOnTertiaryContainer = Color(0xFFFFDBCA)

private val StoneDarkBackground = Color(0xFF0F1511)
private val StoneDarkOnBackground = Color(0xFFDFE4DD)
private val StoneDarkSurface = Color(0xFF0F1511)
private val StoneDarkOnSurface = Color(0xFFDFE4DD)
private val StoneDarkSurfaceVariant = Color(0xFF404942)
private val StoneDarkOnSurfaceVariant = Color(0xFFC0C9C0)
private val StoneDarkOutline = Color(0xFF8A938B)
private val StoneDarkOutlineVariant = Color(0xFF404942)
private val StoneDarkSurfaceContainerLowest = Color(0xFF0A0F0C)
private val StoneDarkSurfaceContainerLow = Color(0xFF171D19)
private val StoneDarkSurfaceContainer = Color(0xFF1B211D)
private val StoneDarkSurfaceContainerHigh = Color(0xFF252B27)
private val StoneDarkSurfaceContainerHighest = Color(0xFF303632)
private val StoneDarkSurfaceBright = Color(0xFF353B37)

val OpenHikesLightColorScheme: ColorScheme = lightColorScheme(
    primary = TealLightPrimary,
    onPrimary = TealLightOnPrimary,
    primaryContainer = TealLightPrimaryContainer,
    onPrimaryContainer = TealLightOnPrimaryContainer,
    inversePrimary = TealDarkPrimary,
    secondary = TealLightSecondary,
    onSecondary = TealLightOnSecondary,
    secondaryContainer = TealLightSecondaryContainer,
    onSecondaryContainer = TealLightOnSecondaryContainer,
    tertiary = BlazeLightTertiary,
    onTertiary = BlazeLightOnTertiary,
    tertiaryContainer = BlazeLightTertiaryContainer,
    onTertiaryContainer = BlazeLightOnTertiaryContainer,
    background = StoneLightBackground,
    onBackground = StoneLightOnBackground,
    surface = StoneLightSurface,
    onSurface = StoneLightOnSurface,
    surfaceVariant = StoneLightSurfaceVariant,
    onSurfaceVariant = StoneLightOnSurfaceVariant,
    outline = StoneLightOutline,
    outlineVariant = StoneLightOutlineVariant,
    surfaceContainerLowest = StoneLightSurfaceContainerLowest,
    surfaceContainerLow = StoneLightSurfaceContainerLow,
    surfaceContainer = StoneLightSurfaceContainer,
    surfaceContainerHigh = StoneLightSurfaceContainerHigh,
    surfaceContainerHighest = StoneLightSurfaceContainerHighest
)

val OpenHikesDarkColorScheme: ColorScheme = darkColorScheme(
    primary = TealDarkPrimary,
    onPrimary = TealDarkOnPrimary,
    primaryContainer = TealDarkPrimaryContainer,
    onPrimaryContainer = TealDarkOnPrimaryContainer,
    inversePrimary = TealLightPrimary,
    secondary = TealDarkSecondary,
    onSecondary = TealDarkOnSecondary,
    secondaryContainer = TealDarkSecondaryContainer,
    onSecondaryContainer = TealDarkOnSecondaryContainer,
    tertiary = BlazeDarkTertiary,
    onTertiary = BlazeDarkOnTertiary,
    tertiaryContainer = BlazeDarkTertiaryContainer,
    onTertiaryContainer = BlazeDarkOnTertiaryContainer,
    background = StoneDarkBackground,
    onBackground = StoneDarkOnBackground,
    surface = StoneDarkSurface,
    surfaceBright = StoneDarkSurfaceBright,
    onSurface = StoneDarkOnSurface,
    surfaceVariant = StoneDarkSurfaceVariant,
    onSurfaceVariant = StoneDarkOnSurfaceVariant,
    outline = StoneDarkOutline,
    outlineVariant = StoneDarkOutlineVariant,
    surfaceContainerLowest = StoneDarkSurfaceContainerLowest,
    surfaceContainerLow = StoneDarkSurfaceContainerLow,
    surfaceContainer = StoneDarkSurfaceContainer,
    surfaceContainerHigh = StoneDarkSurfaceContainerHigh,
    surfaceContainerHighest = StoneDarkSurfaceContainerHighest
)
