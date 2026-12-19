package app.openhikes.core.testing.android

import android.content.res.Resources
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationSample
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.ui.R
import app.openhikes.core.ui.format.HikeMetricsFormatter
import kotlin.math.roundToInt

/**
 * What an elevation chart should say with a finger at a fraction of its width: the readout above
 * the plot and the position TalkBack reads, both for the plotted sample nearest that distance.
 */
object ElevationScrubReadings {
    private const val PERCENT = 100

    /** The distance along [profile] a finger at [fraction] of the chart's width stands for. */
    fun distanceUnder(profile: RouteProfile, fraction: Float): Double = fraction * profile.totalDistanceMeters

    fun readout(profile: RouteProfile, distanceMeters: Double, unit: DistanceUnit): String {
        val sample = sampleAt(profile, distanceMeters)
        return "${HikeMetricsFormatter.formatElevation(sample.elevationMeters, unit)} · " +
            HikeMetricsFormatter.formatDistance(sample.distanceMeters, unit)
    }

    fun spokenPosition(
        resources: Resources,
        profile: RouteProfile,
        distanceMeters: Double,
        unit: DistanceUnit
    ): String {
        val sample = sampleAt(profile, distanceMeters)
        return resources.getString(
            R.string.elevation_chart_state_description,
            HikeMetricsFormatter.formatSpokenElevation(sample.elevationMeters, unit),
            HikeMetricsFormatter.formatSpokenDistance(sample.distanceMeters, unit),
            ((profile.fractionComplete(sample.distanceMeters) ?: 0.0) * PERCENT).roundToInt()
        )
    }

    private fun sampleAt(profile: RouteProfile, distanceMeters: Double): ElevationSample =
        checkNotNull(profile.sampleAt(distanceMeters)) { "The profile has no heights" }
}
