package app.openhikes.feature.hikes

import app.openhikes.core.map.MapFocus
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class LibraryHikeLandingsTest {
    private val gate = MapFocusGate().apply { observe(MapFocus(screens = listOf("home", "preview"))) }
    private val recording = FakeRecordingController()
    private val imports = GpxImportLandings()
    private val landings = LibraryHikeLandings(gate, recording, FakeTrailWalkController(), imports)

    @Test
    fun aHikeFromAnotherScreenLandsWhereAnImportedFileDoes() {
        val focus = landings.claim()
        assertThat(landings.holds(focus)).isTrue()

        val hike = HikeSummary(id = HikeId("saved"), title = "Thumsee", distanceMeters = 1.0, dateEpochMillis = 0L)
        landings.land(focus, hike)

        assertThat(imports.landings.tryReceive().getOrNull()).isEqualTo(GpxImportLanding(focus, listOf(hike)))
    }

    @Test
    fun aNewerChoiceOrARecordingStartedSinceKeepsTheMap() = runTest {
        val beforeBack = landings.claim()
        gate.observe(MapFocus(screens = listOf("home")))
        assertThat(landings.holds(beforeBack)).isFalse()

        val beforeRecording = landings.claim()
        recording.start()
        assertThat(landings.holds(beforeRecording)).isFalse()
        // Asked for with that recording under way, a hike may open over it.
        assertThat(landings.holds(landings.claim())).isTrue()
    }
}
