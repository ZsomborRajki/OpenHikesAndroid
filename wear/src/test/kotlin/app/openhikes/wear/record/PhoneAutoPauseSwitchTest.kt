package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
        val payload = WatchLinkCodec.encodeAutoPauseSetting(isOn)
        switch.receive(WearableMessage("phone", WatchLinkPaths.SETTINGS, payload))
        runCurrent()
    }

    @Test
    fun itIsOnUntilThePhoneSaysOtherwise() = runTest {
        assertThat(switch().isOn()).isTrue()
    }

    @Test
    fun whatThePhoneSaidIsKeptForTheNextRun() = runTest {
        val switch = switch()
        told(switch, isOn = false)
        assertThat(switch.isOn()).isFalse()
        assertThat(switch().isOn()).isFalse()

        told(switch, isOn = true)
        assertThat(switch.isOn()).isTrue()
        assertThat(switch().isOn()).isTrue()
        assertThat(marker.exists()).isFalse()
    }

    @Test
    fun aSwitchThatCannotBeKeptStillCountsForThisRun() = runTest {
        val switch = switch(offMarker = File(folder.root, "missing/auto-pause-off"))

        told(switch, isOn = false)

        assertThat(switch.isOn()).isFalse()
    }

    @Test
    fun anotherMessageOrOneThatDoesNotSayChangesNothing() = runTest {
        val switch = switch()
        told(switch, isOn = false)

        switch.receive(WearableMessage("phone", WatchLinkPaths.SETTINGS, "nope".encodeToByteArray()))
        switch.receive(
            WearableMessage("phone", WatchLinkPaths.RECORDING, WatchLinkCodec.encodeAutoPauseSetting(true))
        )
        runCurrent()

        assertThat(switch.isOn()).isFalse()
        assertThat(marker.exists()).isTrue()
    }
}
