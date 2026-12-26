package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp

val SearchBarTouchTarget = 48.dp

/** Use the same line metrics for the hint and the query, including at larger font scales. */
@Composable
fun searchPillTextStyle(): TextStyle = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, lineHeight = 24.sp)

/**
 * Keeps the map and Offline Maps search pills the same height. Material reserves 16dp above
 * and below the text, so a fixed 48dp height would squeeze the line into 16dp. Measure the
 * full line, then trim only the spare padding so the pill can grow with the text. Material
 * gives the full-screen search field the pill's height, so it needs the same space back.
 */
fun Modifier.compactSearchField(): Modifier = heightIn(min = SearchBarTouchTarget)
    .layout { measurable, constraints ->
        val trim = (SearchBarDefaults.InputFieldHeight - SearchBarTouchTarget).roundToPx()
        val field = measurable.measure(constraints.offset(vertical = trim))
        layout(field.width, field.height - trim) {
            field.placeRelative(0, -trim / 2)
        }
    }
