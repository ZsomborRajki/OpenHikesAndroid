package app.openhikes.core.ui.navigation

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import kotlinx.serialization.Serializable

/**
 * Marker interface for all Navigation 3 route keys in OpenHikes.
 */
interface OpenHikesRoute : NavKey

/**
 * Marker interface for routes drawn over the whole window, map and sheet or side panel included,
 * rather than inside the sheet or the side panel. They stay on the same app-owned back stack, so
 * rotating, resizing, process death and predictive back treat them like any other route.
 */
interface FullWindowRoute : OpenHikesRoute

/**
 * Marker interface for routes tied to a specific [HikeId] so deleting that hike strips
 * all of its destinations atomically from the shared back stack.
 */
interface HikeScopedRoute : OpenHikesRoute {
    val hikeId: HikeId
}

/**
 * Marker interface for routes whose screen may hold Back: it puts up a question of its own when Back
 * would lose something, or waits for a save that would end with the screen. Only the screen knows
 * whether it has reason to, so a request that goes back past it hands it Back rather than closing it;
 * see [OpenHikesNavigator.returnTo].
 */
interface HoldsBackRoute : OpenHikesRoute

/**
 * Root home screen hosted inside the adaptive bottom sheet / docked side panel.
 */
@Serializable
data object MapHomeRoute : OpenHikesRoute

/**
 * Yearly, prior-year, monthly, and all-time hiking totals & records destination.
 */
@Serializable
data object LibraryTotalsRoute : OpenHikesRoute

/**
 * Hike detail screen pushed onto the shared adaptive back stack.
 */
@Serializable
data class HikeDetailRoute(override val hikeId: HikeId) : HikeScopedRoute

/**
 * Route line appearance editor pushed from [HikeDetailRoute].
 */
@Serializable
data class RouteStyleRoute(override val hikeId: HikeId) : HikeScopedRoute

/**
 * Interactive route trimmer and step editor pushed from [HikeDetailRoute].
 */
@Serializable
data class RouteEditRoute(override val hikeId: HikeId) :
    HikeScopedRoute,
    HoldsBackRoute

/**
 * Finished walk summary destination pushed from [HikeDetailRoute] or walk completion.
 */
@Serializable
data class WalkSummaryRoute(override val hikeId: HikeId, val walkId: String) : HikeScopedRoute

/**
 * Full-window shareable walk photo card flow (photo chooser and interactive card editor) pushed
 * from [WalkSummaryRoute].
 */
@Serializable
data class WalkShareRoute(override val hikeId: HikeId, val walkId: String) :
    HikeScopedRoute,
    FullWindowRoute

/**
 * Saved or recording hike place detail destination pushed from a hike's Places list or map pin.
 */
@Serializable
data class HikePlaceDetailRoute(override val hikeId: HikeId, val placeId: String) :
    HikeScopedRoute,
    HoldsBackRoute

/**
 * Center-map placement form for adding a custom place to a hike.
 */
@Serializable
data class AddHikePlaceRoute(override val hikeId: HikeId, val initialLatitude: Double, val initialLongitude: Double) :
    HikeScopedRoute,
    HoldsBackRoute

/**
 * OpenStreetMap corridor and area search around a saved hike's route.
 */
@Serializable
data class PlacesAroundRoute(override val hikeId: HikeId) : HikeScopedRoute

/**
 * OpenStreetMap nearby places browser around an active recording.
 */
@Serializable
data class PlacesNearbyRoute(
    override val hikeId: HikeId,
    val initialLatitude: Double? = null,
    val initialLongitude: Double? = null
) : HikeScopedRoute

/**
 * Quick place picker opened while recording: offers *Places Nearby*, nearby OSM matches,
 * and *Add Your Own Place*.
 */
@Serializable
data class RecordingAddPlaceRoute(
    override val hikeId: HikeId,
    val latitude: Double? = null,
    val longitude: Double? = null
) : HikeScopedRoute

/**
 * Full-screen swipeable photograph viewer pushed over a hike, a place or an active recording.
 */
@Serializable
data class HikePhotoViewerRoute(override val hikeId: HikeId, val startPhotoId: String) :
    HikeScopedRoute,
    FullWindowRoute

/**
 * Device photo library discovery review destination for matching photos taken during a hike.
 */
@Serializable
data class PhotoDiscoveryRoute(override val hikeId: HikeId) : HikeScopedRoute

/**
 * Application settings destination pushed onto the shared adaptive back stack.
 */
@Serializable
data object SettingsRoute : OpenHikesRoute

/** A page within Settings. Offline Maps already has its own destination. */
@Serializable
data class SettingsCategoryRoute(val category: SettingsCategory) : OpenHikesRoute

enum class SettingsCategory {
    HIKING,
    NOTIFICATIONS,
    HEALTH_PHOTOS,
    STORAGE,
    BACKUP,
    ABOUT
}

/**
 * Live GPS trail recording destination pushed onto the shared adaptive back stack.
 */
@Serializable
data object RecordingRoute : OpenHikesRoute

/**
 * Trail Maker destination pushed from the home map toolbar to draw a new trail on the live map.
 */
@Serializable
data object TrailMakerRoute : HoldsBackRoute

/**
 * Map Modes destination pushed from the floating map controls to pick base map style, toggle
 * the hiking routes overlay, and jump to Offline Maps while keeping the live map visible.
 */
@Serializable
data object MapModesRoute : OpenHikesRoute

/**
 * Offline countries catalog & download manager destination.
 *
 * When [overMap] is `true`, draws country polygon outlines on the live map and supports tapping
 * countries on the map or framing the camera on row selection.
 */
@Serializable
data class OfflineMapsRoute(val overMap: Boolean = true) : OpenHikesRoute

/**
 * Curated community trail preview destination pushed from the Community tab or a map pin.
 */
@Serializable
data class CommunityTrailPreviewRoute(val listingId: String) : OpenHikesRoute

/**
 * A hike someone shared as an `openhikes.app` link, shown over the map with *Add to My Hikes*.
 * [linkId] is the link's 22-symbol id, already checked by `SharedHikeLinkId.parse`; the key
 * carries it so the screen opens again after the process is recreated. Opening it saves nothing.
 */
@Serializable
data class SharedHikeRoute(val linkId: String) : OpenHikesRoute

/**
 * Full-screen dark swipeable viewer for Wikimedia Commons photographs from a curated trail
 * preview (`ownerKey = listingId`) or an area photo search (`ownerKey = "area"`).
 */
@Serializable
data class CommunityPhotoViewerRoute(val ownerKey: String, val startPhotoId: String) : FullWindowRoute

/**
 * Detail card for a single area Wikimedia Commons photograph tapped on the Community map.
 */
@Serializable
data class CommonsPhotoDetailRoute(val photoId: String) : OpenHikesRoute

/**
 * Adaptive photo grid for a cluster of area Wikimedia Commons photographs standing at one spot.
 */
@Serializable
data class CommonsPhotoGroupRoute(val groupId: String) : OpenHikesRoute

/**
 * A place the hiker looked up in map search: a pin on the map and a sheet naming it. The place
 * travels in the key itself, since search results are not stored anywhere.
 */
@Serializable
data class SearchedPlaceRoute(val title: String, val subtitle: String, val latitude: Double, val longitude: Double) :
    OpenHikesRoute

/**
 * The forecast sheet for one given place, pushed from a looked-up place's sheet. It shows that
 * place whatever the home sheet's weather chip is about, and carries the place so it survives recreation.
 *
 * Opened from a severe-weather notification it is about where the warning was checked, and carries
 * the [warning] as well, so the sheet shows it with no forecast to be had. [name] is empty when the
 * notification named no place.
 */
@Serializable
data class PlaceWeatherRoute(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val warning: OpenedWeatherWarning? = null
) : OpenHikesRoute

/**
 * Weather forecast sheet the weather chip opens, from the home sheet, a hike or a recording.
 */
@Serializable
data object WeatherDetailRoute : OpenHikesRoute

/**
 * Multibound installer registering a feature module's destinations on the shared [EntryProviderScope].
 */
typealias EntryProviderInstaller = EntryProviderScope<NavKey>.(OpenHikesNavigator) -> Unit

/** Entry metadata naming the parent entry's content key when a page shares its ViewModels. */
const val PARENT_VIEW_MODEL_STORE = "openhikes.parentViewModelStore"
