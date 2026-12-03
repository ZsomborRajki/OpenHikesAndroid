package app.openhikes.feature.routeedit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteIndexRange
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Route Checks Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun RouteChecksLightPreview() {
    RouteChecksPreviewHost(darkTheme = false)
}

@PreviewTest
@Preview(name = "Route Checks Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun RouteChecksDarkPreview() {
    RouteChecksPreviewHost(darkTheme = true)
}

@PreviewTest
@Preview(
    name = "Route Checks Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 960,
    fontScale = 2.0f
)
@Composable
fun RouteChecksLargeFontPreview() {
    RouteChecksPreviewHost(darkTheme = false)
}

@Composable
private fun RouteChecksPreviewHost(darkTheme: Boolean) {
    val snapped = RouteCheck(
        id = 0,
        kind = RouteCheck.Kind.SNAPPED,
        savedChoice = RouteCheck.Choice.Matched,
        savedRange = RouteIndexRange(0, 4),
        rawRange = RouteIndexRange(0, 4),
        trailName = "Thumsee Ridge Path"
    )
    val ambiguous = RouteCheck(
        id = 1,
        kind = RouteCheck.Kind.AMBIGUOUS,
        savedChoice = RouteCheck.Choice.Gps,
        savedRange = RouteIndexRange(4, 8),
        rawRange = RouteIndexRange(4, 8),
        alternatives = listOf(
            RouteCheck.Alternative(
                id = 0,
                points = listOf(RouteCoordinate(47.718, 12.831), RouteCoordinate(47.719, 12.832)),
                trailNames = listOf("West Ridge Branch")
            ),
            RouteCheck.Alternative(
                id = 1,
                points = listOf(RouteCoordinate(47.718, 12.831), RouteCoordinate(47.719, 12.833)),
                trailNames = listOf("East Forest Track")
            )
        )
    )
    val items = listOf(
        RouteCheckDisplayItem(
            check = snapped,
            availableChoices = snapped.availableChoices,
            choiceMeters = mapOf(
                RouteCheck.Choice.Matched to 620.0,
                RouteCheck.Choice.Gps to 635.0
            ),
            isFocused = true
        ),
        RouteCheckDisplayItem(
            check = ambiguous,
            availableChoices = ambiguous.availableChoices,
            choiceMeters = mapOf(
                RouteCheck.Choice.Gps to 290.0,
                RouteCheck.Choice.Alternative(0) to 310.0,
                RouteCheck.Choice.Alternative(1) to 345.0
            ),
            isFocused = false
        )
    )
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                RouteChecksCard(
                    checks = items,
                    distanceUnit = DistanceUnit.METRIC,
                    enabled = true,
                    lockedBySteps = false,
                    onFocusCheck = {},
                    onChooseCheck = { _, _ -> }
                )
                RouteLooksGoodButton(enabled = true, onClick = {})
            }
        }
    }
}
