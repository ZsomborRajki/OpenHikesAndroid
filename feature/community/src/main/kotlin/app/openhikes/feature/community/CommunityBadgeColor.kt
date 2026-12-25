package app.openhikes.feature.community

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance

// At relative luminance 0.18 both black (4.6:1) and white (4.57:1) clear 4.5:1.
// Use the darker ink above it and the lighter ink below it, on the opaque badge as drawn.
private const val BADGE_LUMINANCE_THRESHOLD = 0.18f

internal fun badgeTextColor(background: Color): Color =
    if (background.luminance() > BADGE_LUMINANCE_THRESHOLD) Color.Black else Color.White

internal fun savedBadgeBackground(tint: Color, card: Color): Color = tint.copy(alpha = 0.18f).compositeOver(card)
