package app.openhikes.feature.trailmaker

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailStopTrail
import app.openhikes.core.model.TrailWaypoint
import app.openhikes.core.testing.android.FakeStopPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailStopGround
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrailStopNamerTest {
    private val hut = GeoCoordinate(47.7225, 12.8301)
    private val pass = GeoCoordinate(47.4012, 12.9530)
    private val village = GeoCoordinate(47.7180, 12.8317)

    private val geocoder = FakeStopPlaceSearchSource()
    private val names = mutableListOf<Pair<TrailStopQuestion, String>>()
    private val heights = mutableListOf<Pair<TrailStopQuestion, Double>>()

    @Test
    fun aNamedHutNamesTheStopWithoutAskingTheGeocoderOrTheGraph() = runTest {
        val ground = FakeTrailStopGround(
            isAvailable = true,
            placeNameProvider = { "Lakeshore Hut" },
            heightProvider = { 1_104.0 }
        )
        val stop = TrailWaypoint.at(hut, id = "a")
        namer(ground).nameUnnamed(listOf(stop))
        runCurrent()

        assertThat(names).containsExactly(TrailStopQuestion(stop) to "Lakeshore Hut")
        assertThat(heights).containsExactly(TrailStopQuestion(stop) to 1_104.0)
        assertThat(geocoder.reverseNamesAsked).isEmpty()
        assertThat(ground.trailsAsked).isEmpty()
    }

    @Test
    fun anUnnamedPassIsMeasuredButNotNamed() = runTest {
        val ground = FakeTrailStopGround(
            isAvailable = true,
            trailProvider = { TrailStopTrail.Unnamed },
            heightProvider = { 2_104.0 }
        )
        val stop = TrailWaypoint.at(pass, id = "pass")
        val namer = namer(ground)
        namer.nameUnnamed(listOf(stop))
        runCurrent()

        assertThat(names).isEmpty()
        assertThat(heights).containsExactly(TrailStopQuestion(stop) to 2_104.0)
        // Asked once: a spot that answered nothing is not asked about again on the next edit.
        namer.nameUnnamed(listOf(stop))
        runCurrent()
        assertThat(ground.placeNamesAsked).hasSize(1)
        assertThat(geocoder.reverseNamesAsked).hasSize(1)
        assertThat(ground.heightsAsked).hasSize(1)
    }

    @Test
    fun aMissingPlaceSquareFallsToANearbyAddressAndThenToTheTrail() = runTest {
        geocoder.reverseNameProvider = { coordinate -> if (coordinate == village) "Seestraße 4, Thumsee" else null }
        val ground = FakeTrailStopGround(
            isAvailable = true,
            trailProvider = { TrailStopTrail.Named("Thumsee Shore Path") }
        )
        val inVillage = TrailWaypoint.at(village, id = "v")
        val onPath = TrailWaypoint.at(hut, id = "p")
        namer(ground).nameUnnamed(listOf(inVillage, onPath))
        runCurrent()

        assertThat(names).containsExactly(
            TrailStopQuestion(inVillage) to "Seestraße 4, Thumsee",
            TrailStopQuestion(onPath) to "Thumsee Shore Path"
        ).inOrder()
        assertThat(ground.trailsAsked).containsExactly(hut)
    }

    @Test
    fun aStopTheHikerNamedKeepsItsNameAndIsOnlyMeasured() = runTest {
        val ground = FakeTrailStopGround(
            isAvailable = true,
            placeNameProvider = { "Lakeshore Hut" },
            heightProvider = { 900.0 }
        )
        val named = TrailWaypoint.at(hut, name = "Lunch", id = "n")
        namer(ground).nameUnnamed(listOf(named))
        runCurrent()

        assertThat(names).isEmpty()
        assertThat(ground.placeNamesAsked).isEmpty()
        assertThat(geocoder.reverseNamesAsked).isEmpty()
        assertThat(heights).containsExactly(TrailStopQuestion(named) to 900.0)
    }

    @Test
    fun aDelayedGraphNamesTheStopOnceALegEndingThereHasLanded() = runTest {
        var graphArrived = false
        val ground = FakeTrailStopGround(
            isAvailable = true,
            trailProvider = {
                if (graphArrived) TrailStopTrail.Named("Thumsee Shore Path") else TrailStopTrail.Unread
            }
        )
        val start = TrailWaypoint.at(hut, id = "s")
        val end = TrailWaypoint.at(village, name = "Car Park", id = "e")
        val namer = namer(ground)
        namer.nameUnnamed(listOf(start, end))
        runCurrent()
        assertThat(names).isEmpty()

        // A leg elsewhere lands: nothing about this stop.
        namer.lookAgainForTrails(listOf(start, end), TrailLegEnds(pass, village))
        runCurrent()
        assertThat(ground.trailsAsked).hasSize(1)

        graphArrived = true
        namer.lookAgainForTrails(listOf(start, end), TrailLegEnds(hut, village))
        runCurrent()
        assertThat(names).containsExactly(TrailStopQuestion(start) to "Thumsee Shore Path")

        // Answered: a second leg landing there asks nothing more.
        namer.lookAgainForTrails(listOf(start, end), TrailLegEnds(village, hut))
        runCurrent()
        assertThat(ground.trailsAsked).hasSize(2)
    }

    @Test
    fun aLegLandingWhileTheSecondLookIsOutAsksOnceMore() = runTest {
        val gate = CompletableDeferred<Unit>()
        var looks = 0
        val ground = FakeTrailStopGround(
            isAvailable = true,
            trailProvider = {
                looks += 1
                when (looks) {
                    1 -> TrailStopTrail.Unread
                    2 -> {
                        gate.await()
                        TrailStopTrail.Unread
                    }
                    else -> TrailStopTrail.Named("Shore Path")
                }
            }
        )
        val stop = TrailWaypoint.at(hut, id = "s")
        val namer = namer(ground)
        namer.nameUnnamed(listOf(stop))
        runCurrent()
        namer.lookAgainForTrails(listOf(stop), TrailLegEnds(village, hut))
        runCurrent()
        namer.lookAgainForTrails(listOf(stop), TrailLegEnds(hut, pass))
        gate.complete(Unit)
        runCurrent()

        assertThat(names).containsExactly(TrailStopQuestion(stop) to "Shore Path")
        assertThat(looks).isEqualTo(3)
    }

    @Test
    fun aMovedStopIsANewQuestionAndMovingItBackHandsOverWhatItsSpotAnswered() = runTest {
        val ground = FakeTrailStopGround(
            isAvailable = true,
            placeNameProvider = { coordinate -> if (coordinate == hut) "Lakeshore Hut" else null },
            heightProvider = { coordinate -> if (coordinate == hut) 880.0 else 2_104.0 }
        )
        val atHut = TrailWaypoint.at(hut, id = "a")
        val namer = namer(ground)
        namer.nameUnnamed(listOf(atHut))
        runCurrent()

        val dragged = atHut.copy(latitude = pass.latitude, longitude = pass.longitude)
        namer.nameUnnamed(listOf(dragged))
        runCurrent()
        assertThat(heights.last()).isEqualTo(TrailStopQuestion(dragged) to 2_104.0)

        names.clear()
        heights.clear()
        namer.nameUnnamed(listOf(atHut))
        runCurrent()
        assertThat(names).containsExactly(TrailStopQuestion(atHut) to "Lakeshore Hut")
        assertThat(heights).containsExactly(TrailStopQuestion(atHut) to 880.0)
        assertThat(ground.placeNamesAsked).containsExactly(hut, pass).inOrder()
    }

    @Test
    fun clearingDropsAnAnswerStillOnItsWay() = runTest {
        val gate = CompletableDeferred<Unit>()
        val ground = FakeTrailStopGround(
            isAvailable = true,
            placeNameProvider = {
                gate.await()
                "Lakeshore Hut"
            },
            heightProvider = { 880.0 }
        )
        val namer = namer(ground)
        namer.nameUnnamed(listOf(TrailWaypoint.at(hut, id = "a")))
        runCurrent()
        namer.clear()
        gate.complete(Unit)
        runCurrent()

        assertThat(names).isEmpty()
        assertThat(heights).isEmpty()
        assertThat(ground.heightsAsked).isEmpty()
    }

    @Test
    fun withNoMapDataOnlyTheGeocoderIsAskedAndOnlyForANameAsBefore() = runTest {
        val ground = FakeTrailStopGround(isAvailable = false)
        namer(ground).nameUnnamed(listOf(TrailWaypoint.at(hut, id = "a"), TrailWaypoint.at(pass, "Col", "b")))
        runCurrent()

        assertThat(geocoder.reverseNamesAsked).containsExactly(hut)
        assertThat(ground.placeNamesAsked + ground.trailsAsked + ground.heightsAsked).isEmpty()
    }

    private fun TestScope.namer(ground: FakeTrailStopGround) = TrailStopNamer(
        scope = backgroundScope,
        geocoder = geocoder,
        ground = ground,
        onNamed = { question, name -> names += question to name },
        onMeasured = { question, height -> heights += question to height }
    )
}
