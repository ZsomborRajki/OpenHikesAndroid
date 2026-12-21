package app.openhikes.core.designsystem.icon

import androidx.annotation.DrawableRes
import app.openhikes.core.designsystem.R

/**
 * Material Symbols vector drawable resources shared across OpenHikes UI modules.
 */
object OpenHikesIcons {
    @DrawableRes val Search: Int = R.drawable.ic_search_24

    @DrawableRes val Close: Int = R.drawable.ic_close_24

    @DrawableRes val Settings: Int = R.drawable.ic_settings_24

    @DrawableRes val Notifications: Int = R.drawable.ic_notifications_24

    @DrawableRes val Storage: Int = R.drawable.ic_storage_24

    @DrawableRes val ArrowBack: Int = R.drawable.ic_arrow_back_24

    @DrawableRes val Add: Int = R.drawable.ic_add_24

    @DrawableRes val Remove: Int = R.drawable.ic_remove_24

    @DrawableRes val Explore: Int = R.drawable.ic_explore_24

    @DrawableRes val Layers: Int = R.drawable.ic_layers_24

    @DrawableRes val OpenInNew: Int = R.drawable.ic_open_in_new_24

    @DrawableRes val Info: Int = R.drawable.ic_info_24

    @DrawableRes val Landscape: Int = R.drawable.ic_landscape_24

    @DrawableRes val UploadFile: Int = R.drawable.ic_upload_file_24

    @DrawableRes val Download: Int = R.drawable.ic_download_24

    @DrawableRes val Edit: Int = R.drawable.ic_edit_24

    @DrawableRes val Delete: Int = R.drawable.ic_delete_24

    @DrawableRes val FitScreen: Int = R.drawable.ic_fit_screen_24

    @DrawableRes val Watch: Int = R.drawable.ic_watch_24

    @DrawableRes val Palette: Int = R.drawable.ic_palette_24

    @DrawableRes val ChevronRight: Int = R.drawable.ic_chevron_right_24

    @DrawableRes val Check: Int = R.drawable.ic_check_24

    /**
     * Still the walking figure, the same drawing as [DirectionsWalk], wherever the app means a hike.
     * It becomes [HikerWithPole] app-wide in one later change, with every screen's goldens at once.
     */
    @DrawableRes val Hiking: Int = R.drawable.ic_hiking_24

    /**
     * The true Material Icons "hiking" figure, walking stick and pack (filled, from
     * google/material-design-icons `src/social/hiking/materialicons/24px.svg`, Apache 2.0). Only
     * Trail Maker's Hiking mode draws it for now, so it never looks like Walking beside it; the shared
     * [Hiking] is still the walking figure and switches to this in one later change.
     */
    @DrawableRes val HikerWithPole: Int = R.drawable.ic_hiker_with_pole_24

    @DrawableRes val Record: Int = R.drawable.ic_radio_button_checked_24

    @DrawableRes val Pause: Int = R.drawable.ic_pause_24

    @DrawableRes val PlayArrow: Int = R.drawable.ic_play_arrow_24

    @DrawableRes val Stop: Int = R.drawable.ic_stop_24

    @DrawableRes val Warning: Int = R.drawable.ic_warning_24

    @DrawableRes val History: Int = R.drawable.ic_history_24

    @DrawableRes val TrendingUp: Int = R.drawable.ic_trending_up_24

    @DrawableRes val Map: Int = R.drawable.ic_map_24

    @DrawableRes val Sort: Int = R.drawable.ic_sort_24

    @DrawableRes val Refresh: Int = R.drawable.ic_refresh_24

    @DrawableRes val CheckCircle: Int = R.drawable.ic_check_circle_24

    @DrawableRes val ExpandMore: Int = R.drawable.ic_expand_more_24

    @DrawableRes val ExpandLess: Int = R.drawable.ic_expand_less_24

    @DrawableRes val WifiOff: Int = R.drawable.ic_wifi_off_24

    @DrawableRes val PoiWater: Int = R.drawable.ic_poi_water_24

    @DrawableRes val PoiToilets: Int = R.drawable.ic_poi_toilets_24

    @DrawableRes val PoiBench: Int = R.drawable.ic_poi_bench_24

    @DrawableRes val PoiShelter: Int = R.drawable.ic_poi_shelter_24

    @DrawableRes val PoiViewpoint: Int = R.drawable.ic_poi_viewpoint_24

    @DrawableRes val PoiPeak: Int = R.drawable.ic_poi_peak_24

    @DrawableRes val PoiSaddle: Int = R.drawable.ic_poi_saddle_24

    @DrawableRes val PoiParking: Int = R.drawable.ic_poi_parking_24

    @DrawableRes val PoiHospital: Int = R.drawable.ic_poi_hospital_24

    @DrawableRes val PoiPharmacy: Int = R.drawable.ic_poi_pharmacy_24

    @DrawableRes val PoiTrain: Int = R.drawable.ic_poi_train_24

    @DrawableRes val PoiBus: Int = R.drawable.ic_poi_bus_24

    @DrawableRes val PoiHotel: Int = R.drawable.ic_poi_hotel_24

    @DrawableRes val PoiRestaurant: Int = R.drawable.ic_poi_restaurant_24

    @DrawableRes val PoiCafe: Int = R.drawable.ic_poi_cafe_24

    @DrawableRes val VolumeUp: Int = R.drawable.ic_volume_up_24

    @DrawableRes val VolumeOff: Int = R.drawable.ic_volume_off_24

    @DrawableRes val Directions: Int = R.drawable.ic_directions_24

    @DrawableRes val Route: Int = R.drawable.ic_route_24

    @DrawableRes val ContentCut: Int = R.drawable.ic_content_cut_24

    @DrawableRes val Undo: Int = R.drawable.ic_undo_24

    @DrawableRes val SwapHoriz: Int = R.drawable.ic_swap_horiz_24

    @DrawableRes val Loop: Int = R.drawable.ic_loop_24

    @DrawableRes val Flag: Int = R.drawable.ic_flag_24

    @DrawableRes val DirectionsCar: Int = R.drawable.ic_directions_car_24

    @DrawableRes val Straighten: Int = R.drawable.ic_straighten_24

    @DrawableRes val ChevronLeft: Int = R.drawable.ic_chevron_left_24

    @DrawableRes val MoreHoriz: Int = R.drawable.ic_more_horiz_24

    @DrawableRes val UTurnRight: Int = R.drawable.ic_u_turn_right_24

    @DrawableRes val DirectionsWalk: Int = R.drawable.ic_directions_walk_24

    @DrawableRes val DirectionsBike: Int = R.drawable.ic_directions_bike_24

    @DrawableRes val MyLocation: Int = R.drawable.ic_my_location_24

    @DrawableRes val LocationSearching: Int = R.drawable.ic_location_searching_24

    @DrawableRes val Navigation: Int = R.drawable.ic_navigation_24

    @DrawableRes val Place: Int = R.drawable.ic_place_24

    @DrawableRes val Share: Int = R.drawable.ic_share_24

    @DrawableRes val ArrowUpward: Int = R.drawable.ic_arrow_upward_24

    @DrawableRes val ArrowDownward: Int = R.drawable.ic_arrow_downward_24

    @DrawableRes val PoiCamp: Int = R.drawable.ic_poi_camp_24

    @DrawableRes val PoiJunction: Int = R.drawable.ic_poi_junction_24

    @DrawableRes val AddLocation: Int = R.drawable.ic_add_location_24

    @DrawableRes val AddCircle: Int = R.drawable.ic_add_circle_24

    @DrawableRes val PhotoCamera: Int = R.drawable.ic_photo_camera_24

    @DrawableRes val PhotoLibrary: Int = R.drawable.ic_photo_library_24

    @DrawableRes val Photo: Int = R.drawable.ic_photo_24

    @DrawableRes val CloudOff: Int = R.drawable.ic_cloud_off_24

    @DrawableRes val CloudDownload: Int = R.drawable.ic_cloud_download_24

    @DrawableRes val BrokenImage: Int = R.drawable.ic_broken_image_24

    @DrawableRes val FolderZip: Int = R.drawable.ic_folder_zip_24

    @DrawableRes val RadioButtonUnchecked: Int = R.drawable.ic_radio_button_unchecked_24

    @DrawableRes val BarChart: Int = R.drawable.ic_bar_chart_24

    @DrawableRes val DragHandle: Int = R.drawable.ic_drag_handle_24

    @DrawableRes val SwapVert: Int = R.drawable.ic_swap_vert_24

    @DrawableRes val CalendarToday: Int = R.drawable.ic_calendar_today_24

    @DrawableRes val SortByAlpha: Int = R.drawable.ic_sort_by_alpha_24

    @DrawableRes val TrendingDown: Int = R.drawable.ic_trending_down_24

    @DrawableRes val Speed: Int = R.drawable.ic_speed_24

    @DrawableRes val FormatListBulleted: Int = R.drawable.ic_format_list_bulleted_24

    @DrawableRes val WbSunny: Int = R.drawable.ic_wb_sunny_24

    @DrawableRes val ClearNight: Int = R.drawable.ic_clear_night_24

    @DrawableRes val PartlyCloudyDay: Int = R.drawable.ic_partly_cloudy_day_24

    @DrawableRes val PartlyCloudyNight: Int = R.drawable.ic_partly_cloudy_night_24

    @DrawableRes val Cloud: Int = R.drawable.ic_cloud_24

    @DrawableRes val Foggy: Int = R.drawable.ic_foggy_24

    @DrawableRes val Rainy: Int = R.drawable.ic_rainy_24

    @DrawableRes val Thunderstorm: Int = R.drawable.ic_thunderstorm_24

    @DrawableRes val AcUnit: Int = R.drawable.ic_ac_unit_24

    @DrawableRes val Air: Int = R.drawable.ic_air_24

    @DrawableRes val WbTwilight: Int = R.drawable.ic_wb_twilight_24

    @DrawableRes val Thermostat: Int = R.drawable.ic_thermostat_24

    @DrawableRes val WaterDrop: Int = R.drawable.ic_water_drop_24

    @DrawableRes val Visibility: Int = R.drawable.ic_visibility_24

    @DrawableRes val Schedule: Int = R.drawable.ic_schedule_24

    @DrawableRes val TouchApp: Int = R.drawable.ic_touch_app_24

    @DrawableRes val AltRoute: Int = R.drawable.ic_alt_route_24

    @DrawableRes val VisibilityOff: Int = R.drawable.ic_visibility_off_24

    @DrawableRes val Dashboard: Int = R.drawable.ic_dashboard_24

    /**
     * The launcher icon's foreground, the glass sphere and the trail across it: an adaptive icon's
     * 108 units with the middle 72 shown, for a signature on a picture that leaves the app. It
     * stands on [LauncherBackground].
     */
    @DrawableRes val LauncherForeground: Int = R.mipmap.ic_launcher_foreground

    /** The launcher icon's ground and the glow round the sphere, behind [LauncherForeground]. */
    @DrawableRes val LauncherBackground: Int = R.mipmap.ic_launcher_background
}
