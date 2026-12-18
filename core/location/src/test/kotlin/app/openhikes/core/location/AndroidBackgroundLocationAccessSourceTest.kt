package app.openhikes.core.location

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.BackgroundLocationAccess
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidBackgroundLocationAccessSourceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val source = AndroidBackgroundLocationAccessSource(app)

    @Test
    fun readsEachStepOfAndroidsTwoStepGrant() {
        assertThat(source.current()).isEqualTo(BackgroundLocationAccess.NONE)

        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        assertThat(source.current()).isEqualTo(BackgroundLocationAccess.WHILE_IN_USE)

        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        assertThat(source.current()).isEqualTo(BackgroundLocationAccess.ALL_THE_TIME_APPROXIMATE)

        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertThat(source.current()).isEqualTo(BackgroundLocationAccess.ALL_THE_TIME)
        assertThat(source.current().canWatch).isTrue()
    }

    @Test
    fun aGrantTakenBackInAndroidsSettingsReadsAsWhileInUse() {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION
        )

        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

        assertThat(source.current()).isEqualTo(BackgroundLocationAccess.WHILE_IN_USE)
        assertThat(source.current().canWatch).isFalse()
    }
}
