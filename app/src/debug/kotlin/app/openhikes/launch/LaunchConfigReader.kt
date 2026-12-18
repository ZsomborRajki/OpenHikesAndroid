package app.openhikes.launch

import android.content.Intent
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.OfflineCountriesLaunchScenarios
import app.openhikes.core.model.GeoCoordinate

/**
 * Debug-only parser for test harness launch overrides supplied via [Intent] extras or key-value maps.
 */
object LaunchConfigReader {
    const val EXTRA_UI_TESTING = "ui_testing"
    const val EXTRA_EXPANDED_SHEET = "ui_test_expanded_sheet"
    const val EXTRA_ISOLATED_DATASTORE = "ui_test_isolated_datastore"
    const val EXTRA_IN_MEMORY_DB = "ui_test_in_memory_db"
    const val EXTRA_OFFLINE = "ui_test_offline"
    const val EXTRA_MAP_START = "ui_test_map_start"
    const val EXTRA_IMPORT_GPX = "ui_test_import_gpx"
    const val EXTRA_OFFLINE_COUNTRIES = "ui_test_offline_countries"
    const val EXTRA_FAIL_FIRST_SAVE = "ui_test_fail_first_save"
    const val EXTRA_REFUSE_HIKE_DELETION = "ui_test_refuse_hike_deletion"
    const val EXTRA_ENABLE_LOCATION = "ui_test_enable_location"
    const val EXTRA_AUTO_PAUSE_SECONDS = "ui_test_auto_pause_seconds"
    const val EXTRA_DISABLE_AUTO_RECOVERY = "ui_test_disable_auto_recovery"
    const val EXTRA_SEED_WALKS = "ui_test_seed_walks"
    const val EXTRA_TRAIL_GRAPH = "ui_test_trail_graph"
    const val EXTRA_TRAIL_POINTS = "ui_test_trail_points"
    const val EXTRA_SEED_PHOTO_COUNT = "ui_test_seed_photo_count"
    const val EXTRA_OMIT_SEEDED_PHOTO_FILES = "ui_test_omit_seeded_photo_files"
    const val EXTRA_STUB_PHOTO_LIBRARY_COUNT = "ui_test_stub_photo_library_count"
    const val EXTRA_STUB_PHOTO_LIBRARY_ACCESS = "ui_test_stub_photo_library_access"
    const val EXTRA_SEED_HIKES = "ui_test_seed_hikes"
    const val EXTRA_SEED_NEARBY_TRAILS = "ui_test_seed_nearby_trails"
    const val EXTRA_ELEVATION = "ui_test_elevation"
    const val EXTRA_COMMUNITY = "ui_test_community"
    const val EXTRA_HIKE_COMMONS = "ui_test_hike_commons"
    const val EXTRA_WEATHER = "ui_test_weather"
    const val EXTRA_MAP_SEARCH = "ui_test_map_search"
    const val EXTRA_TIPS = "ui_test_tips"

    /** Owns OpenHikes Pro without Google Play, to try the Pro maps (see `LaunchConfig.grantsPro`). */
    const val EXTRA_GRANTS_PRO = "ui_test_grants_pro"

    fun fromIntent(intent: Intent?): LaunchConfig {
        val extras = intent?.extras ?: return LaunchConfig.Production
        val map = HashMap<String, String?>()
        for (key in extras.keySet()) {
            @Suppress("DEPRECATION")
            map[key] = extras.get(key)?.toString()
        }
        return fromArguments(map)
    }

    fun fromArguments(arguments: Map<String, String?>): LaunchConfig {
        val isUiTesting = arguments[EXTRA_UI_TESTING]?.toBooleanStrictOrNull() == true
        if (!isUiTesting) return LaunchConfig.Production

        val offlineCountriesScenario = sanitizeFixtureName(arguments[EXTRA_OFFLINE_COUNTRIES])
        return LaunchConfig(
            isUiTesting = true,
            startsWithExpandedSheet = arguments.boolFlag(EXTRA_EXPANDED_SHEET),
            useIsolatedDataStore = arguments.boolFlag(EXTRA_ISOLATED_DATASTORE),
            useInMemoryDatabase = arguments.boolFlag(EXTRA_IN_MEMORY_DB),
            // A no-signal launch runs the live square sources, so it is always offline.
            simulatesOffline = arguments.boolFlag(EXTRA_OFFLINE) ||
                offlineCountriesScenario == OfflineCountriesLaunchScenarios.NO_SIGNAL,
            mapStart = parseMapStart(arguments[EXTRA_MAP_START]),
            importedGpxFixtureName = sanitizeFixtureName(arguments[EXTRA_IMPORT_GPX]),
            offlineCountriesScenarioName = offlineCountriesScenario,
            failsFirstSave = arguments.boolFlag(EXTRA_FAIL_FIRST_SAVE),
            refusesHikeDeletion = arguments.boolFlag(EXTRA_REFUSE_HIKE_DELETION),
            enableSimulatedLocation = arguments.boolFlag(EXTRA_ENABLE_LOCATION),
            autoPauseSecondsOverride = parsePositiveSeconds(arguments[EXTRA_AUTO_PAUSE_SECONDS]),
            disableAutomaticRecovery = arguments.boolFlag(EXTRA_DISABLE_AUTO_RECOVERY),
            seedWalkPresetName = sanitizeFixtureName(arguments[EXTRA_SEED_WALKS]),
            trailGraphFixtureName = sanitizeFixtureName(arguments[EXTRA_TRAIL_GRAPH]),
            trailPointsScenarioName = sanitizeFixtureName(arguments[EXTRA_TRAIL_POINTS]),
            seedPhotoCount = parseNonNegativeInt(arguments[EXTRA_SEED_PHOTO_COUNT]) ?: 0,
            omitSeededPhotoFiles = arguments.boolFlag(EXTRA_OMIT_SEEDED_PHOTO_FILES),
            stubPhotoLibraryCount = parseNonNegativeInt(arguments[EXTRA_STUB_PHOTO_LIBRARY_COUNT]),
            stubPhotoLibraryAccess = sanitizeFixtureName(arguments[EXTRA_STUB_PHOTO_LIBRARY_ACCESS]),
            seedHikeCount = parseNonNegativeInt(arguments[EXTRA_SEED_HIKES]) ?: 0,
            seedNearbyTrails = arguments.boolFlag(EXTRA_SEED_NEARBY_TRAILS),
            elevationScenarioName = sanitizeFixtureName(arguments[EXTRA_ELEVATION]),
            communityScenarioName = sanitizeFixtureName(arguments[EXTRA_COMMUNITY]),
            seedsHikeCommonsPhotos = arguments.boolFlag(EXTRA_HIKE_COMMONS),
            weatherScenarioName = sanitizeFixtureName(arguments[EXTRA_WEATHER]),
            mapSearchScenarioName = sanitizeFixtureName(arguments[EXTRA_MAP_SEARCH]),
            showsTips = arguments.boolFlag(EXTRA_TIPS),
            grantsPro = arguments.boolFlag(EXTRA_GRANTS_PRO)
        )
    }

    fun merge(base: LaunchConfig, intent: Intent?): LaunchConfig {
        val fromIntent = fromIntent(intent)
        if (!fromIntent.isUiTesting) return base
        return mergeScenarioOverrides(
            mergeFixtureOverrides(mergeFlagOverrides(base, fromIntent), fromIntent),
            fromIntent
        )
    }

    private fun mergeFlagOverrides(base: LaunchConfig, override: LaunchConfig): LaunchConfig = base.copy(
        isUiTesting = true,
        startsWithExpandedSheet = base.startsWithExpandedSheet || override.startsWithExpandedSheet,
        useIsolatedDataStore = base.useIsolatedDataStore || override.useIsolatedDataStore,
        useInMemoryDatabase = base.useInMemoryDatabase || override.useInMemoryDatabase,
        simulatesOffline = base.simulatesOffline || override.simulatesOffline,
        failsFirstSave = base.failsFirstSave || override.failsFirstSave,
        refusesHikeDeletion = base.refusesHikeDeletion || override.refusesHikeDeletion,
        enableSimulatedLocation = base.enableSimulatedLocation || override.enableSimulatedLocation,
        disableAutomaticRecovery = base.disableAutomaticRecovery || override.disableAutomaticRecovery,
        omitSeededPhotoFiles = base.omitSeededPhotoFiles || override.omitSeededPhotoFiles,
        seedNearbyTrails = base.seedNearbyTrails || override.seedNearbyTrails,
        seedsHikeCommonsPhotos = base.seedsHikeCommonsPhotos || override.seedsHikeCommonsPhotos,
        showsTips = base.showsTips || override.showsTips,
        grantsPro = base.grantsPro || override.grantsPro
    )

    private fun mergeFixtureOverrides(base: LaunchConfig, override: LaunchConfig): LaunchConfig = base.copy(
        mapStart = override.mapStart ?: base.mapStart,
        importedGpxFixtureName = override.importedGpxFixtureName ?: base.importedGpxFixtureName,
        offlineCountriesScenarioName = override.offlineCountriesScenarioName ?: base.offlineCountriesScenarioName,
        autoPauseSecondsOverride = override.autoPauseSecondsOverride ?: base.autoPauseSecondsOverride,
        seedWalkPresetName = override.seedWalkPresetName ?: base.seedWalkPresetName,
        trailGraphFixtureName = override.trailGraphFixtureName ?: base.trailGraphFixtureName,
        trailPointsScenarioName = override.trailPointsScenarioName ?: base.trailPointsScenarioName,
        seedPhotoCount = override.seedPhotoCount.takeIf { it > 0 } ?: base.seedPhotoCount,
        stubPhotoLibraryCount = override.stubPhotoLibraryCount ?: base.stubPhotoLibraryCount,
        stubPhotoLibraryAccess = override.stubPhotoLibraryAccess ?: base.stubPhotoLibraryAccess,
        seedHikeCount = override.seedHikeCount.takeIf { it > 0 } ?: base.seedHikeCount
    )

    private fun mergeScenarioOverrides(base: LaunchConfig, override: LaunchConfig): LaunchConfig = base.copy(
        elevationScenarioName = override.elevationScenarioName ?: base.elevationScenarioName,
        communityScenarioName = override.communityScenarioName ?: base.communityScenarioName,
        weatherScenarioName = override.weatherScenarioName ?: base.weatherScenarioName,
        mapSearchScenarioName = override.mapSearchScenarioName ?: base.mapSearchScenarioName
    )

    private fun parseNonNegativeInt(raw: String?): Int? = raw?.trim()?.toIntOrNull()?.takeIf { it >= 0 }

    private fun parsePositiveSeconds(raw: String?): Double? = raw?.trim()
        ?.toDoubleOrNull()
        ?.takeIf { it.isFinite() && it > 0.0 }

    private fun Map<String, String?>.boolFlag(key: String): Boolean = this[key]?.toBooleanStrictOrNull() == true

    private fun parseMapStart(raw: String?): GeoCoordinate? = raw?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.split(',')
        ?.takeIf { it.size == 2 }
        ?.let { parts ->
            val latitude = parts[0].trim().toDoubleOrNull()
            val longitude = parts[1].trim().toDoubleOrNull()
            if (latitude != null && longitude != null) {
                runCatching { GeoCoordinate(latitude = latitude, longitude = longitude) }.getOrNull()
            } else {
                null
            }
        }

    private fun sanitizeFixtureName(raw: String?): String? = raw?.trim()?.takeIf { value ->
        value.isNotEmpty() && !value.contains('/') && !value.contains('\\') && !value.contains("..")
    }
}
