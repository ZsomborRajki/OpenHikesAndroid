package app.openhikes.feature.trailmaker

import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.model.TrailDraftPlace
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import com.google.common.truth.Truth.assertThat
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What *Search This Area* found is measured along the line once for each line, away from the thread
 * that draws, and an answer about a line the drawing has left never replaces a newer one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrailDraftFoundAlongLineTest {
    private val south = GeoCoordinate(47.7000, 12.8300)
    private val north = GeoCoordinate(47.7100, 12.8300)
    private val nearSouth = place("near-south", GeoCoordinate(47.7020, 12.8301))
    private val nearNorth = place("near-north", GeoCoordinate(47.7080, 12.8301))

    private val allKinds = TrailPlaceSymbol.entries.toSet()
    private val measuring = HeldDispatcher()
    private var landed = 0
    private val engine = TrailDraftEngine().apply {
        append(south, name = "")
        append(north, name = "")
        addPlaces(listOf(nearNorth, nearSouth))
    }

    private fun TestScope.found() = TrailDraftFoundAlongLine(
        scope = backgroundScope,
        engine = engine,
        defaultDispatcher = measuring,
        onLanded = { landed += 1 }
    )

    private val TrailDraftFoundAlongLine.rows
        get() = foundPlaceRows(engine, allKinds, places).map { it.id to it.isOnTheLine }

    @Test
    fun theRowsKeepTheLastAnswerUntilTheOneAboutTheNewLineLands() = runTest {
        val found = found()
        found.refresh(allKinds, emptyList())
        runCurrent()
        // Handed to the other dispatcher, and nothing listed out of order meanwhile.
        assertThat(found.rows).isEmpty()
        measuring.runNext()
        runCurrent()
        assertThat(found.rows).containsExactly("near-south" to true, "near-north" to true).inOrder()

        // Walked from the north now, and past only one of them.
        engine.moveWaypoint(fromIndex = 1, toIndex = 0)
        engine.move(waypointAt = 1, to = GeoCoordinate(47.7060, 12.8300))
        found.refresh(allKinds, emptyList())
        runCurrent()
        assertThat(found.rows).containsExactly("near-south" to true, "near-north" to true).inOrder()
        assertThat(landed).isEqualTo(1)

        measuring.runNext()
        runCurrent()
        assertThat(found.rows).containsExactly("near-north" to true, "near-south" to false).inOrder()
        assertThat(landed).isEqualTo(2)
    }

    @Test
    fun anAnswerAboutAnOlderLineNeverLands() = runTest {
        val found = found()
        found.refresh(allKinds, emptyList())
        runCurrent()
        engine.moveWaypoint(fromIndex = 1, toIndex = 0)
        found.refresh(allKinds, emptyList())
        runCurrent()
        assertThat(measuring.size).isEqualTo(2)

        measuring.runLast()
        runCurrent()
        val newest = found.places
        assertThat(found.rows.map { it.first }).containsExactly("near-north", "near-south").inOrder()
        measuring.runNext()
        runCurrent()

        assertThat(found.places).isSameInstanceAs(newest)
        assertThat(landed).isEqualTo(1)
    }

    @Test
    fun whatLeavesTheLineAsItIsMeasuresNothingAgain() = runTest {
        val found = found()
        val photos = listOf(photoAt(nearSouth.coordinate))
        found.refresh(allKinds, photos)
        runCurrent()
        assertThat(measuring.size).isEqualTo(2)
        measuring.runNext()
        measuring.runNext()
        runCurrent()
        assertThat(found.photos).containsExactly("commons:1", true)

        engine.beginRouting(engine.legs.map { it.ends })
        found.refresh(allKinds, photos)
        engine.stopRouting()
        found.refresh(allKinds, photos)
        engine.describe(engine.waypoints.first().id, south, name = "Thumsee")
        found.refresh(allKinds, photos)
        runCurrent()

        assertThat(measuring.size).isEqualTo(0)
    }

    @Test
    fun photosTakenOffLeaveAtOnceAndThePlacesStay() = runTest {
        val found = found()
        found.refresh(allKinds, listOf(photoAt(nearSouth.coordinate)))
        runCurrent()
        measuring.runNext()
        measuring.runNext()
        runCurrent()
        assertThat(found.photos).hasSize(1)

        found.refresh(allKinds, emptyList())

        assertThat(found.photos).isEmpty()
        assertThat(found.rows).hasSize(2)
        assertThat(measuring.size).isEqualTo(0)
    }

    @Test
    fun aMeasurementUnderWayIsDroppedOnceEveryPlaceIsHidden() = runTest {
        val found = found()
        found.refresh(allKinds, emptyList())
        runCurrent()

        found.refresh(shownSymbols = setOf(TrailPlaceSymbol.SUMMIT), photos = emptyList())
        measuring.runNext()
        runCurrent()

        assertThat(found.places.places).isEmpty()
        assertThat(landed).isEqualTo(0)
        assertThat(measuring.size).isEqualTo(0)
    }

    @Test
    fun nothingLandsAfterAReset() = runTest {
        val found = found()
        found.refresh(allKinds, listOf(photoAt(nearSouth.coordinate)))
        runCurrent()

        found.reset()
        measuring.runNext()
        measuring.runNext()
        runCurrent()

        assertThat(found.places.places).isEmpty()
        assertThat(found.photos).isEmpty()
        assertThat(landed).isEqualTo(0)
    }

    /** Keeps every block it is given until the test runs it, in whichever order. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val held = ArrayDeque<Runnable>()

        val size: Int
            get() = held.size

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            held.addLast(block)
        }

        fun runNext() = held.removeFirst().run()

        fun runLast() = held.removeLast().run()
    }

    private fun place(id: String, at: GeoCoordinate) = TrailPoint(
        id = id,
        hikeId = TrailDraftPlace.UNASSIGNED_HIKE_ID,
        coordinate = at,
        name = id,
        symbol = TrailPlaceSymbol.WATER.rawValue
    )

    private fun photoAt(at: GeoCoordinate) = CommonsTrailPhoto(
        id = "commons:1",
        pageId = 1,
        coordinate = at,
        capturedAtEpochMillis = 1_700_000_000_000L,
        thumbnailUrl = "https://upload.wikimedia.org/thumb/1.jpg",
        credit = CommonsPhotoCredit(
            author = "Clara Berg",
            license = CommonsPhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:IMG_1.jpg"
            )
        )
    )
}
