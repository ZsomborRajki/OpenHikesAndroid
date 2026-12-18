package app.openhikes.health

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HealthConnectPrivacyActivityTest {
    @Test
    fun healthConnectsWhyLinkOpensThePrivacyPolicyAndOnlyTheSystemMayFollowIt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val usage = Intent(Intent.ACTION_VIEW_PERMISSION_USAGE)
            .addCategory(CATEGORY_HEALTH_PERMISSIONS)
            .setPackage(context.packageName)

        val handlers = context.packageManager.queryIntentActivities(usage, PackageManager.MATCH_ALL)
        val alias = handlers.single().activityInfo
        assertThat(alias.exported).isTrue()
        assertThat(alias.permission).isEqualTo(Manifest.permission.START_VIEW_PERMISSION_USAGE)
        assertThat(alias.targetActivity).isEqualTo(HealthConnectPrivacyActivity::class.java.name)

        val activity = Robolectric.buildActivity(HealthConnectPrivacyActivity::class.java).create().get()

        val opened = shadowOf(activity).nextStartedActivity
        assertThat(opened.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(opened.dataString).isEqualTo("https://openhikes.app/privacy/")
        assertThat(activity.isFinishing).isTrue()
    }

    @Test
    @Config(qualifiers = "hu-rHU")
    fun thePolicyOpensInTheLanguageTheAppIsShownIn() {
        val activity = Robolectric.buildActivity(HealthConnectPrivacyActivity::class.java).create().get()

        assertThat(shadowOf(activity).nextStartedActivity.dataString).isEqualTo("https://openhikes.app/hu/privacy/")
    }

    @Test
    fun theAppDeclaresHealthConnectWritePermissionsAndNoReadPermission() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val requested = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions
            .orEmpty()
            .filter { it.startsWith("android.permission.health.") }

        assertThat(requested).containsExactly(
            "android.permission.health.WRITE_EXERCISE",
            "android.permission.health.WRITE_EXERCISE_ROUTE",
            "android.permission.health.WRITE_DISTANCE",
            "android.permission.health.WRITE_ELEVATION_GAINED"
        )
    }

    private companion object {
        const val CATEGORY_HEALTH_PERMISSIONS = "android.intent.category.HEALTH_PERMISSIONS"
    }
}
