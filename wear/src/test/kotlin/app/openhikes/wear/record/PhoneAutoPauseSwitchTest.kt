package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.WatchPhoneSettings
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneAutoPauseSwitchTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val marker: File
        get() = File(folder.root, "auto-pause-off")

    private fun TestScope.switch(offMarker: File = marker) =
        PhoneAutoPauseSwitch(offMarker, UnconfinedTestDispatcher(testScheduler), backgroundScope)

    private fun TestScope.told(switch: PhoneAutoPauseSwitch, isOn: Boolean) {
        val payload = WatchLinkCodec.encodeSettings(WatchPhoneSettings(isOn, junctionWarningsEnabled = !isOn, null))
        switch.receive(WearableMessage("phone", WatchLinkPaths.SETTINGS, payload))
        runCurrent()
    }

    @Test
    fun itIsOnUntilThePhoneSaysOtherwise() = runTest {
        assertThat(switch().isOn().first()).isTrue()
    }

    @Test
    fun whatThePhoneSaidIsKeptForTheNextRun() = runTest {
        val switch = switch()
        told(switch, isOn = false)
        assertThat(switch.isOn().first()).isFalse()
        assertThat(switch().isOn().first()).isFalse()

        told(switch, isOn = true)
        assertThat(switch.isOn().first()).isTrue()
        assertThat(switch().isOn().first()).isTrue()
        assertThat(marker.exists()).isFalse()
    }

    @Test
    fun itIsHeardEachTimeItIsTurned() = runTest {
        val switch = switch()
        val heard = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { switch.isOn().toList(heard) }
        runCurrent()

        told(switch, isOn = false)
        told(switch, isOn = false)
        told(switch, isOn = true)

        assertThat(heard).containsExactly(true, false, true).inOrder()
    }

    @Test
    fun aSwitchThatCannotBeKeptStillCountsForThisRun() = runTest {
        val switch = switch(offMarker = File(folder.root, "missing/auto-pause-off"))

        told(switch, isOn = false)

        assertThat(switch.isOn().first()).isFalse()
    }

    @Test
    fun anotherMessageOrOneThatDoesNotSayChangesNothing() = runTest {
        val switch = switch()
        told(switch, isOn = false)

        switch.receive(WearableMessage("phone", WatchLinkPaths.SETTINGS, "nope".encodeToByteArray()))
        val on = WatchLinkCodec.encodeSettings(WatchPhoneSettings(true, junctionWarningsEnabled = true, null))
        switch.receive(WearableMessage("phone", WatchLinkPaths.RECORDING, on))
        runCurrent()

        assertThat(switch.isOn().first()).isFalse()
        assertThat(marker.exists()).isTrue()
    }
}
