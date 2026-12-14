package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HikeCommonsPhotosTest {
    private val line = listOf(
        RouteCoordinate(47.6680, 13.0250),
        RouteCoordinate(47.6740, 13.0190)
    )
    private val hike =
        Hike(id = HikeId("h"), title = "Gorge", distanceMeters = 800.0, dateEpochMillis = 0L, route = line)

    @Test
    fun owesOnlyAFinishedHikeWithALineNoPhotosAndNoAnswer() {
        assertThat(HikeCommonsPhotos.isOwed(hike)).isTrue()
        assertThat(HikeCommonsPhotos.isOwed(hike.copy(commonsPhotosAsked = true))).isFalse()
        assertThat(HikeCommonsPhotos.isOwed(hike.copy(isRecording = true))).isFalse()
        assertThat(HikeCommonsPhotos.isOwed(hike.copy(route = line.take(1)))).isFalse()
        val photo = HikePhoto(id = "p", hikeId = hike.id, capturedAtEpochMillis = 0L)
        assertThat(HikeCommonsPhotos.isOwed(hike.copy(photos = listOf(photo)))).isFalse()
    }

    @Test
    fun lineRevisionFollowsTheLineButNotItsHeights() {
        val raised = line.map { it.copy(elevationMeters = 900.0) }
        val moved = line + RouteCoordinate(47.6810, 13.0120)

        assertThat(HikeCommonsPhotos.lineRevision(raised)).isEqualTo(HikeCommonsPhotos.lineRevision(line))
        assertThat(HikeCommonsPhotos.lineRevision(moved)).isNotEqualTo(HikeCommonsPhotos.lineRevision(line))
    }
}
