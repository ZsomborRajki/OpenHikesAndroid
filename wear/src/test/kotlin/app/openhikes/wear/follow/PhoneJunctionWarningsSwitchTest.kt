package app.openhikes.wear.follow

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.WatchPhoneSettings
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneJunctionWarningsSwitchTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val marker: File
        get() = File(folder.root, "junction-warnings-on")

    private fun TestScope.switch() =
        PhoneJunctionWarningsSwitch(marker, UnconfinedTestDispatcher(testScheduler), backgroundScope)

    private fun TestScope.told(switch: PhoneJunctionWarningsSwitch, isOn: Boolean?) {
        val payload = WatchLinkCodec.encodeSettings(
            WatchPhoneSettings(isOn != true, junctionWarningsEnabled = isOn, null)
        )
        switch.receive(WearableMessage("phone", WatchLinkPaths.SETTINGS, payload))
        runCurrent()
    }

    @Test
    fun itIsOffUntilThePhoneSaysItIsOn() = runTest {
        assertThat(switch().isOn().first()).isFalse()
    }

    @Test
    fun whatThePhoneSaidIsKeptForTheNextRun() = runTest {
        val switch = switch()
        told(switch, isOn = true)
        assertThat(switch.isOn().first()).isTrue()
        assertThat(switch().isOn().first()).isTrue()

        told(switch, isOn = false)
        assertThat(switch.isOn().first()).isFalse()
        assertThat(switch().isOn().first()).isFalse()
        assertThat(marker.exists()).isFalse()
    }

    /** A phone app from before it told the watch says nothing of this switch. */
    @Test
    fun aPhoneThatDoesNotSayLeavesWhatWasLastHeard() = runTest {
        val switch = switch()
        told(switch, isOn = null)
        assertThat(switch.isOn().first()).isFalse()

        told(switch, isOn = true)
        told(switch, isOn = null)
        assertThat(switch.isOn().first()).isTrue()
    }
}
