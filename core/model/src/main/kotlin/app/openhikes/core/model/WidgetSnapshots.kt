package app.openhikes.core.model

/**
 * Compact precomputed trail payload persisted atomically by the app and rendered by the home
 * screen widget without touching Room or recomputing route matching on widget update threads.
 */
data class SharedTrailSnapshot(
    val hikeId: HikeId,
    val title: String,
    val tintHex: String,
    val totalDistanceMeters: Double,
    val polyline: List<GeoCoordinate>,
    val pauseIndices: List<Int> = emptyList(),
    val elevationLowMeters: Double? = null,
    val elevationHighMeters: Double? = null,
    val elevationGainMeters: Double? = null,
    val elevationLossMeters: Double? = null,
    val liveFix: LiveFix? = null,
    val walk: Walk? = null,
    val updatedAtEpochMillis: Long,
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION
) {
    /**
     * Walk progress snapshot for a trail currently being followed.
     */
    data class Walk(
        val state: State,
        val coveredFraction: Double,
        val furthestDistanceMeters: Double,
        val activeSeconds: Double,
        val startedAtEpochMillis: Long,
        val secondsLeft: Double? = null,
        val metersLeft: Double? = null
    ) {
        enum class State(val storageKey: String) {
            ACTIVE("active"),
            PAUSED("paused"),
            FINISHED("finished");

            companion object {
                fun fromStorageKey(key: String): State? = entries.firstOrNull { it.storageKey == key }
            }
        }
    }

    /**
     * Latest route-matched live position along the trail, carrying the trail profile's elevation
     * at the matched distance so the widget agrees with the in-app elevation chart.
     */
    data class LiveFix(
        val coordinate: GeoCoordinate,
        val distanceAlongRouteMeters: Double,
        val offRouteMeters: Double,
        val timestampEpochMillis: Long,
        val elevationMeters: Double? = null
    )

    val runs: TrailRuns
        get() = TrailRuns(pointCount = polyline.size, pauseIndices = pauseIndices)

    /**
     * Fraction of the route completed by position alone, clamped to `[0, 1]`, or `null` when there
     * is no live fix or no positive finite route length.
     */
    val fractionComplete: Double?
        get() {
            val fix = liveFix ?: return null
            if (!totalDistanceMeters.isFinite() || totalDistanceMeters <= 0.0) return null
            if (!fix.distanceAlongRouteMeters.isFinite()) return null
            return (fix.distanceAlongRouteMeters / totalDistanceMeters).coerceIn(0.0, 1.0)
        }

    /**
     * Remaining distance to the target end of the trail: the active walk's own directed distance
     * left when walking, otherwise distance from [liveFix] to the stored route end.
     */
    val remainingDistanceMeters: Double?
        get() {
            val fix = liveFix ?: return null
            val walkRemaining = walk?.metersLeft?.takeIf { it.isFinite() }
            if (walkRemaining != null) return walkRemaining.coerceAtLeast(0.0)
            if (!totalDistanceMeters.isFinite() || !fix.distanceAlongRouteMeters.isFinite()) return null
            return (totalDistanceMeters - fix.distanceAlongRouteMeters).coerceAtLeast(0.0)
        }

    /**
     * Progress bar fraction: walk coverage while a walk is underway, otherwise [fractionComplete],
     * or `null` when neither is present.
     */
    val progressFraction: Double?
        get() = walk?.coveredFraction?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: fractionComplete

    /**
     * Whether this snapshot carries the same persisted trail content (identity, title, tint,
     * distance, decimated polyline, pause breaks, elevation metrics, and schema version) as
     * [other], ignoring live walk state and snapshot write timestamps.
     */
    fun hasSameTrailContent(other: SharedTrailSnapshot): Boolean = copy(
        liveFix = null,
        walk = null,
        updatedAtEpochMillis = 0L
    ) == other.copy(
        liveFix = null,
        walk = null,
        updatedAtEpochMillis = 0L
    )

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1

        /**
         * Builds a compact [SharedTrailSnapshot] from a full [hike] and optional precomputed
         * [profile], decimating the polyline while keeping pause boundaries intact.
         */
        fun fromHike(
            hike: Hike,
            updatedAtEpochMillis: Long,
            profile: RouteProfile? = null,
            liveFix: LiveFix? = null,
            walk: Walk? = null
        ): SharedTrailSnapshot {
            val resolvedProfile = profile ?: RouteProfile.from(hike.route)
            val decimated = TrailWidgetLineDecimator.decimate(hike.route)
            val elevation = resolvedProfile.elevation
            return SharedTrailSnapshot(
                hikeId = hike.id,
                title = hike.displayTitle,
                tintHex = hike.tintHex,
                totalDistanceMeters = resolvedProfile.totalDistanceMeters,
                polyline = decimated.polyline,
                pauseIndices = decimated.pauseIndices,
                elevationLowMeters = elevation.lowMeters,
                elevationHighMeters = elevation.highMeters,
                elevationGainMeters = elevation.gainMeters,
                elevationLossMeters = elevation.lossMeters,
                liveFix = liveFix,
                walk = walk,
                updatedAtEpochMillis = updatedAtEpochMillis
            )
        }
    }
}

/**
 * Compact live recording payload persisted atomically by the recording engine so the widget and
 * Quick Settings tile stay in sync without touching the track journal on render threads.
 */
data class SharedRecordingSnapshot(
    val sessionId: String,
    val startedAtEpochMillis: Long,
    val distanceMeters: Double,
    val pointCount: Int,
    val polyline: List<GeoCoordinate>,
    val pauseIndices: List<Int> = emptyList(),
    val elevationGainMeters: Double? = null,
    val averageSpeedMps: Double? = null,
    val isCapturingFixes: Boolean = true,
    val updatedAtEpochMillis: Long,
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION
) {
    val runs: TrailRuns
        get() = TrailRuns(pointCount = polyline.size, pauseIndices = pauseIndices)

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/**
 * Single temperature reading published for widgets alongside what subject it describes so a
 * placed widget never displays another mountain's or another valley's temperature.
 *
 * Stored in canonical Celsius so persisted files never depend on the active display unit.
 */
data class SharedWeatherReading(
    val temperatureCelsius: Double,
    val capturedAtEpochMillis: Long,
    val subject: Subject,
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION
) {
    /**
     * Identity-only weather subject reduced to what a widget can match against what it draws.
     */
    sealed interface Subject {
        data object Hiker : Subject

        data class Trail(val hikeId: HikeId) : Subject

        data object Place : Subject
    }

    /**
     * Reading age clamped at zero so a provider clock slightly ahead of the device never reads negative.
     */
    fun ageMillis(nowEpochMillis: Long): Long = (nowEpochMillis - capturedAtEpochMillis).coerceAtLeast(0L)

    val expiresAtEpochMillis: Long
        get() = capturedAtEpochMillis + MAXIMUM_AGE_MILLIS

    fun isExpired(nowEpochMillis: Long): Boolean = ageMillis(nowEpochMillis) >= MAXIMUM_AGE_MILLIS

    fun isAboutTrail(hikeId: HikeId): Boolean = subject == Subject.Trail(hikeId)

    val isAboutHiker: Boolean
        get() = subject == Subject.Hiker

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val MAXIMUM_AGE_MILLIS = 3L * 60L * 60L * 1_000L

        /**
         * Creates a [SharedWeatherReading], rejecting non-finite temperatures at the source.
         */
        fun create(temperatureCelsius: Double, capturedAtEpochMillis: Long, subject: Subject): SharedWeatherReading? =
            if (temperatureCelsius.isFinite()) {
                SharedWeatherReading(
                    temperatureCelsius = temperatureCelsius,
                    capturedAtEpochMillis = capturedAtEpochMillis,
                    subject = subject
                )
            } else {
                null
            }
    }
}

/**
 * Reduces a [WeatherSubject] to its widget-matching identity.
 */
fun WeatherSubject.toSharedWidgetSubject(): SharedWeatherReading.Subject = when (this) {
    is WeatherSubject.Me -> SharedWeatherReading.Subject.Hiker
    is WeatherSubject.Trail -> SharedWeatherReading.Subject.Trail(hikeId)
    is WeatherSubject.Place -> SharedWeatherReading.Subject.Place
}

/**
 * Whether a transition into this badge state should be written to the shared widget weather store.
 *
 * [WeatherBadgeState.Loading] holds the previous corner value while the network fetch is in flight.
 */
val WeatherBadgeState.publishesToWidget: Boolean
    get() = this !is WeatherBadgeState.Loading

/**
 * Converts a [WeatherBadgeState] to a [SharedWeatherReading], returning `null` when unavailable or idle.
 */
fun WeatherBadgeState.toSharedWeatherReading(): SharedWeatherReading? = when (this) {
    is WeatherBadgeState.Reading -> SharedWeatherReading.create(
        temperatureCelsius = snapshot.temperatureCelsius,
        capturedAtEpochMillis = snapshot.capturedAtEpochMillis,
        subject = subject.toSharedWidgetSubject()
    )
    WeatherBadgeState.Idle,
    is WeatherBadgeState.Loading,
    is WeatherBadgeState.Unavailable -> null
}
