package app.openhikes.core.model

/**
 * Slow GPS altitude anchoring combined with fast barometric relative-altitude deltas.
 *
 * The barometer provides clean climb/descent shape from fix to fix while trusted GPS altitudes
 * slowly pull weather pressure drift back toward true elevation. When no barometer is available,
 * returns [AltitudePolicy.trustedAltitude] directly.
 */
class RecordingElevationFilter {
    private var latestRelativeAltitude: Double? = null
    private var relativeAnchor: Double? = null
    private var elevationAnchor: Double? = null

    /**
     * `true` once a finite barometric reading has been received in the current session segment.
     * Auto-pause consults height changes only when barometric because GPS altitude wanders by
     * several metres even while stationary.
     */
    val isBarometric: Boolean
        get() = latestRelativeAltitude != null

    fun reset() {
        restart(elevationMeters = null)
    }

    fun restart(elevationMeters: Double?) {
        latestRelativeAltitude = null
        relativeAnchor = null
        elevationAnchor = elevationMeters?.takeIf { it.isFinite() }
    }

    fun update(relativeAltitudeMeters: Double) {
        if (!relativeAltitudeMeters.isFinite()) return
        latestRelativeAltitude = relativeAltitudeMeters
    }

    fun elevation(fix: LocationFix): Double? =
        elevation(gpsAltitudeMeters = fix.elevationMeters, verticalAccuracyMeters = fix.verticalAccuracyMeters)

    fun elevation(gpsAltitudeMeters: Double?, verticalAccuracyMeters: Double?): Double? {
        val gpsAltitude = AltitudePolicy.trustedAltitude(gpsAltitudeMeters, verticalAccuracyMeters)
        val relativeAltitude = latestRelativeAltitude
        return if (relativeAltitude == null) {
            gpsAltitude
        } else {
            fuseBarometric(relativeAltitude = relativeAltitude, gpsAltitude = gpsAltitude)
        }
    }

    private fun fuseBarometric(relativeAltitude: Double, gpsAltitude: Double?): Double? {
        val existingRelativeAnchor = relativeAnchor
        return if (existingRelativeAnchor == null) {
            seedAnchor(relativeAltitude = relativeAltitude, gpsAltitude = gpsAltitude)
        } else {
            stepFused(
                relativeAltitude = relativeAltitude,
                existingRelativeAnchor = existingRelativeAnchor,
                gpsAltitude = gpsAltitude
            )
        }
    }

    private fun seedAnchor(relativeAltitude: Double, gpsAltitude: Double?): Double? {
        val carriedAnchor = elevationAnchor
        return when {
            carriedAnchor != null -> {
                relativeAnchor = relativeAltitude
                if (gpsAltitude == null) {
                    carriedAnchor
                } else {
                    val corrected = carriedAnchor + (gpsAltitude - carriedAnchor) * GPS_CORRECTION_WEIGHT
                    elevationAnchor = corrected
                    corrected
                }
            }
            gpsAltitude != null -> {
                // Leave relativeAnchor unset until a trusted GPS altitude seeds the anchor so a
                // loose cold-start fix never permanently disables barometric fusion.
                relativeAnchor = relativeAltitude
                elevationAnchor = gpsAltitude
                gpsAltitude
            }
            else -> null
        }
    }

    private fun stepFused(relativeAltitude: Double, existingRelativeAnchor: Double, gpsAltitude: Double?): Double? {
        val currentElevationAnchor = elevationAnchor ?: return gpsAltitude
        var fused = currentElevationAnchor + relativeAltitude - existingRelativeAnchor
        if (gpsAltitude != null) {
            fused += (gpsAltitude - fused) * GPS_CORRECTION_WEIGHT
            relativeAnchor = relativeAltitude
            elevationAnchor = fused
        }
        return fused
    }

    companion object {
        const val GPS_CORRECTION_WEIGHT = 0.02
    }
}
