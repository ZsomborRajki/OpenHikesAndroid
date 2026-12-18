package app.openhikes.wear.tile

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The service's constructor reaches one Hilt's generated base class has. Hilt gives that class
 * `Material3TileService`'s constructors and no Kotlin default-argument constructor, so a call that
 * leaves any argument to its default fails here, as the system would fail to create the tile.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class PhoneRecordingTileServiceTest {
    @Test
    fun theServiceIsCreatedThroughHiltsBaseClass() {
        val service = PhoneRecordingTileService()

        assertThat(service.javaClass.superclass?.simpleName).isEqualTo("Hilt_PhoneRecordingTileService")
    }
}
