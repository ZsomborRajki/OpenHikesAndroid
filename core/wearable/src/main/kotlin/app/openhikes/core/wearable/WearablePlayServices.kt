package app.openhikes.core.wearable

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable

/** What [DataLayerMessageLink] needs of Play services, so that a test can take them away and bring them back. */
internal interface WearablePlayServices {
    /** Whether they can be used at this moment: a check on the device, which shows nothing to the hiker. */
    fun isAvailable(): Boolean

    /** Not to be asked for before they are available, nor is [capabilityClient]. */
    val messageClient: MessageClient
    val capabilityClient: CapabilityClient
}

internal class InstalledPlayServices(private val context: Context) : WearablePlayServices {
    override val messageClient: MessageClient by lazy { Wearable.getMessageClient(context) }
    override val capabilityClient: CapabilityClient by lazy { Wearable.getCapabilityClient(context) }

    override fun isAvailable(): Boolean = try {
        GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    } catch (_: IllegalStateException) {
        // A build without Play services' manifest metadata (a test runtime, or a repackaged
        // build) has no link either; it must never take the app's process down.
        false
    }
}
