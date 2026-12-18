package app.openhikes.health

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.net.toUri
import app.openhikes.core.ui.format.legalPages

/**
 * Where Health Connect sends a hiker who asks why OpenHikes wants its permissions: the privacy
 * policy on openhikes.app, in the language the app is shown in, which says exactly what a hiking
 * session carries. Health Connect reaches it only through the `ViewPermissionUsage` alias in the
 * manifest, which only the system may start.
 */
class HealthConnectPrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val policy = Intent(Intent.ACTION_VIEW, legalPages().privacyPolicyUrl.toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(policy)
        } catch (_: ActivityNotFoundException) {
            // A device with no browser has nowhere to show the policy; Health Connect stays open.
        }
        finish()
    }
}
