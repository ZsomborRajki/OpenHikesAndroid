package app.openhikes.core.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Minimum height of the search pill and the touch targets inside it. */
val SearchBarTouchTarget = 48.dp

/** The map and Offline Maps use the same line metrics for the hint and query as text scales. */
@Composable
@ReadOnlyComposable
fun searchPillTextStyle(): TextStyle = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, lineHeight = 24.sp)
