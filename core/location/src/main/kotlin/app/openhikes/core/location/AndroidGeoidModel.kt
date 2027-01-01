package app.openhikes.core.location

import android.content.Context
import android.location.Location
import android.location.altitude.AltitudeConverter
import app.openhikes.core.common.elevation.GeoidHeight
import app.openhikes.core.common.elevation.GeoidModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The phone's [GeoidModel], from Android's [AltitudeConverter]. That converts a location; asked for
 * one on the ellipsoid, exact to the meter, it answers with sea level itself. The watch app has its
 * own copy: the two share no Android module.
 */
@Singleton
internal class AndroidGeoidModel @Inject constructor(@ApplicationContext private val context: Context) : GeoidModel {
    /** Holds the part of the map in memory, so there is one for the process. Safe from any thread. */
    private val converter = AltitudeConverter()

    override fun loadedHeight(latitude: Double, longitude: Double): GeoidHeight? =
        onEllipsoid(latitude, longitude).takeIf(converter::tryAddMslAltitudeToLocation)?.seaLevel()

    override fun loadHeight(latitude: Double, longitude: Double): GeoidHeight =
        onEllipsoid(latitude, longitude).also { converter.addMslAltitudeToLocation(context, it) }.seaLevel()

    private fun onEllipsoid(latitude: Double, longitude: Double) = Location("").apply {
        this.latitude = latitude
        this.longitude = longitude
        altitude = 0.0
        verticalAccuracyMeters = 0f
    }

    private fun Location.seaLevel() =
        GeoidHeight(meters = -mslAltitudeMeters, errorMeters = mslAltitudeAccuracyMeters.toDouble())
}
