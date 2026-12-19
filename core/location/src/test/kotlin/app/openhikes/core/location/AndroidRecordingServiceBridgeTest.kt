package app.openhikes.core.location

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowApplication

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidRecordingServiceBridgeTest {
    private lateinit var shadowApp: ShadowApplication
    private lateinit var gate: RecordingServicePromotionGate
    private lateinit var bridge: AndroidRecordingServiceBridge

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowApp = shadowOf(app)
        gate = RecordingServicePromotionGate()
        bridge = AndroidRecordingServiceBridge(app, gate)
    }

    @Test
    fun stopRefusedBeforePromotionIsHeldUntilTheServicePromotes() {
        bridge.ensureStarted()
        assertThat(shadowApp.nextStartedService).isNotNull()

        bridge.stopService()

        assertThat(shadowApp.nextStoppedService).isNull()
        assertThat(gate.promoted()).isTrue()
        bridge.stopService()
        assertThat(shadowApp.nextStoppedService).isNotNull()
    }

    @Test
    fun aNewerStartWithdrawsAHeldStop() {
        bridge.ensureStarted()
        bridge.stopService()
        bridge.ensureStarted()

        assertThat(gate.promoted()).isFalse()
        assertThat(shadowApp.nextStoppedService).isNull()
    }
}
