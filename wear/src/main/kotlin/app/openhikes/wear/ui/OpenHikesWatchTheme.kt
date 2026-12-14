package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.dynamicColorScheme

/**
 * Wear OS Material 3, following the watch's dynamic colors when it has them and the phone's
 * outdoor-legible pine palette otherwise.
 */
@Composable
fun OpenHikesWatchTheme(useDynamicColor: Boolean = true, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dynamic = if (useDynamicColor && !LocalInspectionMode.current) dynamicColorScheme(context) else null
    MaterialTheme(colorScheme = dynamic ?: PineWatchColorScheme, content = content)
}

private val PineWatchColorScheme = ColorScheme(
    primary = Color(0xFF8BD5A5),
    primaryDim = Color(0xFF71B98B),
    primaryContainer = Color(0xFF00522C),
    onPrimary = Color(0xFF00391D),
    onPrimaryContainer = Color(0xFFA7F2C0),
    secondary = Color(0xFFB2CCB8),
    secondaryContainer = Color(0xFF344C3C),
    onSecondary = Color(0xFF1D3527),
    onSecondaryContainer = Color(0xFFCDE9D4),
    tertiary = Color(0xFFFFB690),
    tertiaryContainer = Color(0xFF783100),
    onTertiary = Color(0xFF552100),
    onTertiaryContainer = Color(0xFFFFDBCA)
)
