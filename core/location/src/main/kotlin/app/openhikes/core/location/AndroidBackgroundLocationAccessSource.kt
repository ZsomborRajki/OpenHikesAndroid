package app.openhikes.core.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import app.openhikes.core.model.BackgroundLocationAccess
import app.openhikes.core.model.BackgroundLocationAccessSource
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Reads [BackgroundLocationAccess] from Android's grants. Background location comes on top of the
 * foreground grant and takes its precision: approximate while in use means approximate always.
 */
internal class AndroidBackgroundLocationAccessSource @Inject constructor(
    @ApplicationContext private val context: Context
) : BackgroundLocationAccessSource {
    override fun current(): BackgroundLocationAccess {
        val precise = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val approximate = granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        val allTheTime = granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        return when {
            !precise && !approximate -> BackgroundLocationAccess.NONE
            !allTheTime -> BackgroundLocationAccess.WHILE_IN_USE
            !precise -> BackgroundLocationAccess.ALL_THE_TIME_APPROXIMATE
            else -> BackgroundLocationAccess.ALL_THE_TIME
        }
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
