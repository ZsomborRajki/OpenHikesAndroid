package app.openhikes.releasetest

import kotlin.math.abs

/**
 * The test tags the journeys find the app's screens by, copied from `OpenHikesTestTags` in
 * `:core:ui`.
 *
 * The test APK carries no class of the app's: the app under test is minified, so its own classes
 * are renamed, and a class that only compiles against the app would be missing on the device. The
 * journeys therefore keep their own copies of what they read from it, in this source folder, which
 * `:core:map`'s unit tests also compile: `ReleaseJourneyContractTest` fails when a copy here no
 * longer matches the app's value of the same name.
 */
object AppTestTags {
    const val TRAIL_MAP = "trail-map"
    const val MAP_SIDE_PANEL = "map-side-panel"
    const val SHEET_DRAG_HANDLE = "sheet-drag-handle"
    const val HIKE_LIST = "hike-list"
    const val HIKE_LIBRARY_TITLE = "hike-library-title"
    const val HIKE_DETAIL_SCREEN = "hike-detail-screen"
    const val HIKE_DETAIL_TITLE = "hike-detail-title"
    const val RECORD_BUTTON = "record-button"
    const val RECORDING_SCREEN = "recording-screen"
    const val RECORDING_POINT_COUNT = "recording-point-count"
    const val RECORDING_PAUSE_BUTTON = "recording-pause-button"
    const val RECORDING_RESUME_BUTTON = "recording-resume-button"
    const val RECORDING_DISCARD_BUTTON = "recording-discard-button"
    const val RECORDING_STOP_BUTTON = "recording-stop-button"
    const val RECORDING_STOP_DIALOG = "recording-stop-dialog"
    const val RECORDING_STOP_NAME_FIELD = "recording-stop-name-field"
    const val RECORDING_STOP_SAVE_BUTTON = "recording-stop-save-button"
    const val WIDGET_CONFIG_SCREEN = "widget-config-screen"
    const val WEATHER_BADGE = "weather-badge"
}

/**
 * The recording foreground service's notification channel and id, copied from
 * `RecordingNotificationBuilder` in `:core:location` and checked by `ReleaseJourneyContractTest`.
 */
object AppRecordingNotification {
    const val CHANNEL_ID = "openhikes_recording_live"
    const val NOTIFICATION_ID = 3001
}

/**
 * What the app's map looks like where it has no map data, copied from `:core:map` and checked
 * against it the same way as [AppTestTags].
 */
object AppMapLook {
    /**
     * The default map style's background layer (the OpenHikes map's color for ground it has no map
     * of), as `0xRRGGBB`. With no signal, no downloaded country and nothing browsed before, MapLibre
     * draws this and the app's own layers, nothing else.
     */
    const val DEFAULT_STYLE_BACKGROUND_RGB = 0xD5D6D8

    /**
     * The default map style's land (its `earth` layer), as `0xRRGGBB`: what MapLibre draws where a
     * basemap tile from the server covers the ground, as the closed network's tile ([ServedPlan]) does.
     */
    const val DEFAULT_STYLE_LAND_RGB = 0xF2EFE9

    /**
     * The base tints the app assigns to new hikes (`RouteTint.palette`), as `0xRRGGBB`, in order.
     */
    val HIKE_LINE_PALETTE_RGB = listOf(0x1B7F3B, 0xD85A17, 0x1E64B4, 0xB92B47, 0xC4820E, 0x7845A8, 0x0E7C7B, 0x3A5199)

    /**
     * The selected hike's elevation colors from Easiest through Hard (`RouteShade.scale`). The
     * mock GPS climbs 0.5 m per 2 m, which is Hard, and recorded elevations can flatten that grade.
     * The near-black Hardest shade could also match antialiasing on the route's black outline.
     */
    val ELEVATION_SHADE_PALETTE_RGB = listOf(0x2E9E44, 0xE6C200, 0xF57C00, 0xD93025)

    private val hikeLineColors = HIKE_LINE_PALETTE_RGB + ELEVATION_SHADE_PALETTE_RGB

    /** The hike can render in its base tint while the default elevation coloring is prepared. */
    fun isHikeLineColor(pixel: Int): Boolean = hikeLineColors.any { rgb -> matchesRgb(pixel, rgb) }
}

internal fun matchesRgb(pixel: Int, expectedRgb: Int): Boolean = RGB_CHANNEL_SHIFTS.all { shift ->
    abs((pixel shr shift and RGB_CHANNEL) - (expectedRgb shr shift and RGB_CHANNEL)) <= CHANNEL_TOLERANCE
}

private val RGB_CHANNEL_SHIFTS = intArrayOf(16, 8, 0)
private const val RGB_CHANNEL = 0xFF

// Room for rounding in the renderer's color channels.
private const val CHANNEL_TOLERANCE = 6
