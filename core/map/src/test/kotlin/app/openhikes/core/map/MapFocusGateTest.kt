package app.openhikes.core.map

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapActivity
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapFocusGateTest {
    private val home = MapFocus(screens = listOf("home"))
    private val hike = MapFocus(screens = listOf("home", "hike-1"))

    @Test
    fun aTokenHoldsWhileTheHikerStaysOnTheSameScreen() {
        val gate = MapFocusGate()
        gate.observe(home)
        val token = gate.claim(underWay = null)

        // A rotation or a trip to the file picker comes back to an equal back stack.
        gate.observe(home.copy())
        gate.observe(home)

        assertThat(gate.holds(token, underWay = null)).isTrue()
    }

    @Test
    fun openingAnotherScreenAndComingBackIsStillANewerChoice() {
        val gate = MapFocusGate()
        gate.observe(home)
        val token = gate.claim(underWay = null)

        gate.observe(hike)
        gate.observe(home)

        assertThat(gate.holds(token, underWay = null)).isFalse()
    }

    @Test
    fun aRecordingOrAWalkStartingIsANewerChoiceButOneEndingIsNot() {
        val gate = MapFocusGate()
        gate.observe(home)
        val walking = MapActivity.Walk(HikeId("walked"))

        val whileIdle = gate.claim(underWay = null)
        assertThat(gate.holds(whileIdle, underWay = MapActivity.Recording)).isFalse()
        assertThat(gate.holds(whileIdle, underWay = walking)).isFalse()
        assertThat(gate.holds(whileIdle, underWay = null)).isTrue()

        // A file opened during a walk that goes on may still take the map, and so may one whose
        // walk ended by itself meanwhile; another walk taking its place is a newer choice.
        val whileWalking = gate.claim(underWay = walking)
        assertThat(gate.holds(whileWalking, underWay = walking)).isTrue()
        assertThat(gate.holds(whileWalking, underWay = null)).isTrue()
        assertThat(gate.holds(whileWalking, underWay = MapActivity.Walk(HikeId("other")))).isFalse()
        assertThat(gate.holds(whileWalking, underWay = MapActivity.Recording)).isFalse()
    }

    @Test
    fun searchingAndCommunityTrailsAreEachNewerChoices() {
        listOf(
            home.copy(isSearching = true),
            home.copy(isBrowsingCommunity = true)
        ).forEach { changed ->
            val gate = MapFocusGate()
            gate.observe(home)
            val token = gate.claim(underWay = null)

            gate.observe(changed)

            assertThat(gate.holds(token, underWay = null)).isFalse()
        }
    }

    @Test
    fun aSecondClaimOrALinkFromOutsideOutranksTheFirst() {
        val gate = MapFocusGate()
        gate.observe(home)
        val first = gate.claim(underWay = null)
        val second = gate.claim(underWay = null)

        assertThat(gate.holds(first, underWay = null)).isFalse()
        assertThat(gate.holds(second, underWay = null)).isTrue()

        gate.noteChoice()
        assertThat(gate.holds(second, underWay = null)).isFalse()
    }

    @Test
    fun aChangeTheShellHasNotReportedYetCountsWhenItWasMade() {
        val gate = MapFocusGate()
        var shown = home
        val shell = { shown }
        gate.follow(shell)
        gate.observe(home)

        // Search opened, then submitted before the shell drew it: the search is not newer than itself.
        shown = home.copy(isSearching = true)
        val token = gate.claim(underWay = null)
        gate.observe(shown)
        assertThat(gate.holds(token, underWay = null)).isTrue()

        // A hike tapped as the answer comes is newer, though nothing has reported it.
        shown = hike
        assertThat(gate.holds(token, underWay = null)).isFalse()
    }

    @Test
    fun aShellThatIsGoneIsNotAskedAndNeverTakesItsSuccessorAway() {
        val gate = MapFocusGate()
        val old = { hike }
        val new = { home }
        gate.follow(old)
        gate.follow(new)
        gate.unfollow(old)
        gate.observe(home)
        val token = gate.claim(underWay = null)
        assertThat(gate.holds(token, underWay = null)).isTrue()

        gate.follow(old)
        gate.unfollow(old)
        assertThat(gate.holds(token, underWay = null)).isTrue()
    }

    @Test
    fun aTrailOrPhotoTappedOnTheCommunityMapIsANewerChoiceBeforeItOpens() {
        val gate = MapFocusGate()
        val token = gate.claim(underWay = null)

        CommunityOverlayState(gate).emitNavigation { CommunityMapNavigationEvent.OpenPreview(it, "trail") }

        assertThat(gate.holds(token, underWay = null)).isFalse()
    }

    @Test
    fun aClaimTakenBeforeANewShellFirstDrawsStillHolds() {
        val gate = MapFocusGate()
        gate.observe(hike)

        // The hiker left the app; a file opened from Files starts a new activity with nothing restored.
        gate.startFresh()
        val token = gate.claim(underWay = null)
        gate.observe(home)

        assertThat(gate.holds(token, underWay = null)).isTrue()
        gate.observe(hike)
        assertThat(gate.holds(token, underWay = null)).isFalse()
    }
}
