package app.openhikes.feature.map

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.format.coordinateText
import app.openhikes.core.ui.navigation.SearchedPlaceRoute
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ContentPadding = 16.dp
private val ChipSpacing = 8.dp

/**
 * What a looked-up place's sheet can do beyond closing. [onShowTrailsNearby] is `null` where
 * community trails are not offered.
 */
@Immutable
data class SearchedPlaceActions(
    val onClose: () -> Unit = {},
    val onOpenWeather: () -> Unit = {},
    val onShowTrailsNearby: (() -> Unit)? = null
)

/**
 * Route for a place the hiker looked up in map search. Its ViewModel pins the place on the map
 * while the sheet is open.
 */
@Composable
fun SearchedPlaceRoute(route: SearchedPlaceRoute, actions: SearchedPlaceActions, modifier: Modifier = Modifier) {
    hiltViewModel<SearchedPlaceViewModel, SearchedPlaceViewModel.Factory>(key = route.toString()) { factory ->
        factory.create(route)
    }
    SearchedPlaceScreen(
        title = route.title,
        subtitle = route.subtitle,
        coordinate = GeoCoordinate(latitude = route.latitude, longitude = route.longitude),
        actions = actions,
        modifier = modifier
    )
}

/**
 * Sheet naming a place the hiker looked up, the way Google Maps shows a searched place: its name
 * and where it is, a Close button, and what a hiker might want next there, its weather and the
 * community trails around it.
 */
@Composable
fun SearchedPlaceScreen(
    title: String,
    subtitle: String,
    coordinate: GeoCoordinate,
    actions: SearchedPlaceActions,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN)
    ) {
        SheetHeader(
            title = title,
            navigation = SheetHeaderNavigation.CLOSE,
            onNavigate = actions.onClose,
            navigationTestTag = OpenHikesTestTags.SEARCHED_PLACE_CLOSE,
            subtitle = subtitle.takeIf { it.isNotBlank() }?.let { text ->
                {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )
        SearchedPlaceActionRow(actions = actions)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(ContentPadding)
        ) {
            Text(
                text = stringResource(R.string.searched_place_coordinates_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = coordinateText(coordinate),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag(OpenHikesTestTags.SEARCHED_PLACE_COORDINATES)
            )
        }
    }
}

@Composable
private fun SearchedPlaceActionRow(actions: SearchedPlaceActions) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(ChipSpacing),
        modifier = Modifier
            .fillMaxWidth()
            // A lowered sheet can leave less than a button's height: cut the row there, never squash it.
            .clipToBounds()
            .wrapContentHeight(align = Alignment.Top, unbounded = true)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = ContentPadding, vertical = 4.dp)
    ) {
        PlaceActionButton(
            iconRes = OpenHikesIcons.PartlyCloudyDay,
            label = stringResource(R.string.searched_place_weather),
            testTag = OpenHikesTestTags.SEARCHED_PLACE_WEATHER,
            onClick = actions.onOpenWeather
        )
        actions.onShowTrailsNearby?.let { onShowTrailsNearby ->
            PlaceActionButton(
                iconRes = OpenHikesIcons.Hiking,
                label = stringResource(R.string.searched_place_trails_nearby),
                testTag = OpenHikesTestTags.SEARCHED_PLACE_TRAILS_NEARBY,
                onClick = onShowTrailsNearby
            )
        }
    }
}

@Composable
private fun PlaceActionButton(iconRes: Int, label: String, testTag: String, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, modifier = Modifier.testTag(testTag)) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(ButtonDefaults.IconSize)
        )
        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
        Text(text = label, maxLines = 1)
    }
}
