package app.openhikes.core.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.core.content.ContextCompat
import app.openhikes.core.common.motion.MotionSensorAccess
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * [MotionSensorAccess] over [Manifest.permission.ACTIVITY_RECOGNITION] and the phone's
 * [Sensor.TYPE_STEP_COUNTER]. Android ends the app's process when the hiker withdraws a
 * permission in system settings, so a recording recovered after that starts with access refused.
 */
@Singleton
internal class AndroidMotionSensorAccess @Inject constructor(@ApplicationContext private val context: Context) :
    MotionSensorAccess {
    override val isSupported: Boolean =
        context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null

    private val granted = MutableStateFlow(checkGranted())
    override val isGranted: StateFlow<Boolean> = granted.asStateFlow()

    override fun refresh() {
        granted.value = checkGranted()
    }

    private fun checkGranted(): Boolean = isSupported &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
        PackageManager.PERMISSION_GRANTED
}
