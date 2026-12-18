package app.openhikes.core.common

import app.openhikes.core.model.GeoCoordinate

/**
 * Launch configuration injected at the composition root.
 *
 * Production builds always use [LaunchConfig.Production]. Debug builds and test harnesses can
 * supply deterministic overrides for offline mode, isolated stores, and initial map framing.
 */
data class LaunchConfig(
    val isUiTesting: Boolean = false,
    val startsWithExpandedSheet: Boolean = false,
    val useIsolatedDataStore: Boolean = false,
    val useInMemoryDatabase: Boolean = false,
    val simulatesOffline: Boolean = false,
    val mapStart: GeoCoordinate? = null,
    val importedGpxFixtureName: String? = null,
    val offlineCountriesScenarioName: String? = null,
    val failsFirstSave: Boolean = false,
    val refusesHikeDeletion: Boolean = false,
    val enableSimulatedLocation: Boolean = false,
    val autoPauseSecondsOverride: Double? = null,
    val disableAutomaticRecovery: Boolean = false,
    val seedWalkPresetName: String? = null,
    val trailGraphFixtureName: String? = null,
    val trailPointsScenarioName: String? = null,
    val seedPhotoCount: Int = 0,
    val omitSeededPhotoFiles: Boolean = false,
    val stubPhotoLibraryCount: Int? = null,
    val stubPhotoLibraryAccess: String? = null,
    val seedHikeCount: Int = 0,
    val seedNearbyTrails: Boolean = false,
    val elevationScenarioName: String? = null,
    val communityScenarioName: String? = null,
    val seedsHikeCommonsPhotos: Boolean = false,
    val weatherScenarioName: String? = null,
    val mapSearchScenarioName: String? = null,
    val showsTips: Boolean = false,
    /**
     * A debug build's UI-test launch that owns OpenHikes Pro without Google Play, as iOS's
     * `grantsPaidMaps` does, so the Pro maps can be tried on an emulator with no Play Store. Only
     * the debug build's launch parser sets it and only the debug build's billing binding reads it;
     * a release build has neither, so it is always `false` there.
     */
    val grantsPro: Boolean = false
) {
    /**
     * Whether a UI test runs the trail graph and place sources' live paths against the downloaded
     * areas the device holds, with the network refused ([OfflineCountriesLaunchScenarios.NO_SIGNAL]).
     */
    val readsDownloadedAreasWithNoSignal: Boolean
        get() = offlineCountriesScenarioName == OfflineCountriesLaunchScenarios.NO_SIGNAL

    companion object {
        val Production = LaunchConfig()
    }
}

/**
 * Deterministic `ui_test_offline_countries` launch scenarios shared across `:core:network`,
 * `:core:data`, and `:app` tests.
 */
object OfflineCountriesLaunchScenarios {
    /** The bundled catalog is offered and nothing is installed. */
    const val SEEDED = "seeded"

    /** The bundled catalog is offered and Slovenia is recorded as installed, with no files on disk. */
    const val DOWNLOADED = "downloaded"

    /** The tile server refuses the catalog. */
    const val REFUSED = "refused"

    /**
     * No signal: the launch is offline and the tile server refuses the catalog and every file, while
     * the areas a test wrote into the store open for real and the trail graph and place sources run
     * their live paths, so routing and place searches are answered from those downloads alone.
     */
    const val NO_SIGNAL = "no_signal"
}

/**
 * Deterministic `ui_test_weather` launch scenarios shared between `:core:data` and `:app` tests.
 */
object WeatherLaunchScenarios {
    const val SEEDED = "seeded"
    const val ALERTS = "alerts"
    const val STALE = "stale"
    const val ARCTIC = "arctic"
    const val UNAVAILABLE = "unavailable"
}

/**
 * Deterministic `ui_test_map_search` launch scenarios shared between `:core:data` and `:app` tests.
 */
object MapSearchLaunchScenarios {
    const val SEEDED = "seeded"
    const val OFFLINE = "offline"
    const val THROTTLED = "throttled"
    const val EMPTY = "empty"
    const val UNAVAILABLE = "unavailable"
}
