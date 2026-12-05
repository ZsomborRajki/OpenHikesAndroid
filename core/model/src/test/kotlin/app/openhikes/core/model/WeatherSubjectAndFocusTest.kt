package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WeatherSubjectAndFocusTest {
    private val thumsee = GeoCoordinate(47.674, 13.019)
    private val nearby = GeoCoordinate(47.680, 13.025)
    private val budapest = GeoCoordinate(47.4979, 19.0402)
    private val vienna = GeoCoordinate(48.2082, 16.3738)

    @Test
    fun trailSubjectAnchorsAtRouteMidpointAndReturnsNullWhenEmpty() {
        assertThat(WeatherSubject.trail(HikeId("h1"), "Empty", emptyList())).isNull()
        val subject = WeatherSubject.trail(
            hikeId = HikeId("h1"),
            name = "Ridge Loop",
            coordinates = listOf(thumsee, nearby, budapest)
        )
        assertThat(subject).isNotNull()
        assertThat(subject!!.coordinate).isEqualTo(nearby)
        assertThat(subject.key).isEqualTo("trail:h1")
    }

    @Test
    fun recordingPinIgnoresTrailAndPlaceFocusUntilUnpinnedAndKeepsSubjectAfterUnpin() {
        var state = WeatherFocus.pinToHiker(thumsee)
        assertThat(state.isPinnedToHiker).isTrue()
        assertThat(state.subject).isEqualTo(WeatherSubject.Me(thumsee))

        // Search and trail selection are ignored while recording holds the pin.
        state = WeatherFocus.focus(state, WeatherSubject.Place(budapest, "Budapest"))
        assertThat(state.subject).isEqualTo(WeatherSubject.Me(thumsee))
        state = WeatherFocus.focus(state, WeatherSubject.Trail(vienna, HikeId("h1"), "Vienna Woods"))
        assertThat(state.subject).isEqualTo(WeatherSubject.Me(thumsee))

        // Unpinning retains Me without blanking the badge, then allows explicit focus again.
        state = WeatherFocus.unpinFromHiker(state)
        assertThat(state.isPinnedToHiker).isFalse()
        assertThat(state.subject).isEqualTo(WeatherSubject.Me(thumsee))

        state = WeatherFocus.focus(state, WeatherSubject.Place(budapest, "Budapest"))
        assertThat(state.subject).isEqualTo(WeatherSubject.Place(budapest, "Budapest"))
    }

    @Test
    fun hikerMovementFollowsNearbyTrailAndNeverMovesSearchedPlace() {
        val trail = WeatherSubject.Trail(thumsee, HikeId("h1"), "Thumsee Loop")
        val (movedTrail, trailChanged) = WeatherFocus.hikerMoved(WeatherFocusState(subject = trail), nearby)
        assertThat(trailChanged).isTrue()
        assertThat(movedTrail.subject).isEqualTo(trail.moved(nearby))

        // Hiker far away (> 25 km) does not move the browsed trail subject.
        val (farTrail, farChanged) = WeatherFocus.hikerMoved(WeatherFocusState(subject = trail), budapest)
        assertThat(farChanged).isFalse()
        assertThat(farTrail.subject).isEqualTo(trail)

        // Searched place never moves when hiker walks.
        val place = WeatherSubject.Place(budapest, "Budapest")
        val (movedPlace, placeChanged) = WeatherFocus.hikerMoved(WeatherFocusState(subject = place), vienna)
        assertThat(placeChanged).isFalse()
        assertThat(movedPlace.subject).isEqualTo(place)
    }

    @Test
    fun focusOnHikerReclaimsFromPlaceAndKeepsNearbyTrail() {
        val placeState = WeatherFocusState(subject = WeatherSubject.Place(budapest, "Budapest"))
        val (reclaimed, key) = WeatherFocus.focusOnHiker(placeState, thumsee)
        assertThat(reclaimed.subject).isEqualTo(WeatherSubject.Me(thumsee))
        assertThat(key).isEqualTo(WeatherSubject.Me.KEY)

        val trail = WeatherSubject.Trail(thumsee, HikeId("h1"), "Thumsee Loop")
        val (keptTrail, trailKey) = WeatherFocus.focusOnHiker(WeatherFocusState(subject = trail), nearby)
        assertThat(keptTrail.subject).isEqualTo(trail.moved(nearby))
        assertThat(trailKey).isEqualTo(trail.key)
    }

    @Test
    fun isAboutWalkMatchesSameTrailOrNearbySubjectAndRejectsSearchedPlaces() {
        val walkId = HikeId("walk-1")
        assertThat(WeatherSubject.Trail(budapest, walkId, "Walked").isAboutWalk(walkId, null)).isTrue()
        assertThat(WeatherSubject.Me(nearby).isAboutWalk(walkId, thumsee)).isTrue()
        assertThat(WeatherSubject.Me(budapest).isAboutWalk(walkId, thumsee)).isFalse()
        assertThat(WeatherSubject.Place(nearby, "Bad Reichenhall").isAboutWalk(walkId, thumsee)).isFalse()
    }

    @Test
    fun hikerMovedIgnoresStationaryGpsJitterAndAcceptsMeaningfulDisplacementOrFirstFix() {
        val anchored = WeatherFocusState(subject = WeatherSubject.Me(thumsee))
        // ~11 cm north drift must not count as movement or shift the anchor.
        val jitter = GeoCoordinate(thumsee.latitude + 0.000001, thumsee.longitude)
        val (afterJitter, jitterChanged) = WeatherFocus.hikerMoved(anchored, jitter)
        assertThat(jitterChanged).isFalse()
        assertThat(afterJitter.subject).isEqualTo(WeatherSubject.Me(thumsee))

        // ~111 m north (< 500 m threshold) still preserves the anchor.
        val smallStep = GeoCoordinate(thumsee.latitude + 0.001, thumsee.longitude)
        val (afterSmallStep, smallChanged) = WeatherFocus.hikerMoved(afterJitter, smallStep)
        assertThat(smallChanged).isFalse()
        assertThat(afterSmallStep.subject).isEqualTo(WeatherSubject.Me(thumsee))

        // ~805 m move (>= 500 m threshold) updates the subject and signals movement.
        val (afterWalk, walkChanged) = WeatherFocus.hikerMoved(afterSmallStep, nearby)
        assertThat(walkChanged).isTrue()
        assertThat(afterWalk.subject).isEqualTo(WeatherSubject.Me(nearby))

        // First fix when pinned before any coordinate is always accepted.
        val pinnedEmpty = WeatherFocus.pinToHiker(null)
        val (firstFix, firstChanged) = WeatherFocus.hikerMoved(pinnedEmpty, thumsee)
        assertThat(firstChanged).isTrue()
        assertThat(firstFix.subject).isEqualTo(WeatherSubject.Me(thumsee))
    }
}
