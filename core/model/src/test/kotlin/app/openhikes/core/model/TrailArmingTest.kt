package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailArmingTest {
    private val loop = trail("loop", "Riverside Loop", longitude = 11.0)
    private val ridge = trail("ridge", "Ridge Walk", longitude = 11.2)
    private val on = TrailArming(isSwitchOn = true, access = BackgroundLocationAccess.ALL_THE_TIME)

    private fun trail(id: String, title: String, longitude: Double) = Hike(
        id = HikeId(id),
        title = title,
        distanceMeters = 1_000.0,
        dateEpochMillis = 0L,
        route = (0..9).map { RouteCoordinate(latitude = 47.0 + it * 0.001, longitude = longitude) }
    )

    @Test
    fun theSwitchStartsOffAndArmsNothing() {
        val arming = TrailArming().opened(loop, nowEpochMillis = 1L)

        assertThat(arming.armed).isNull()
        assertThat(arming.watches).isFalse()
        assertThat(arming.status).isEqualTo(BackgroundTrailTrackingStatus.OFF)
    }

    @Test
    fun openingATrailWithTheSwitchOnArmsIt() {
        val arming = on.opened(loop, nowEpochMillis = 5L)

        assertThat(arming.armed?.hikeId).isEqualTo(loop.id)
        assertThat(arming.armed?.title).isEqualTo("Riverside Loop")
        assertThat(arming.watches).isTrue()
        assertThat(arming.status).isEqualTo(BackgroundTrailTrackingStatus.WATCHING)
    }

    @Test
    fun theLastTrailOpenedIsTheOneArmed() {
        val arming = on.opened(loop, nowEpochMillis = 5L).opened(ridge, nowEpochMillis = 6L)

        assertThat(arming.armed?.hikeId).isEqualTo(ridge.id)
    }

    @Test
    fun reopeningTheArmedTrailKeepsItsArming() {
        val first = on.opened(loop, nowEpochMillis = 5L)

        assertThat(first.opened(loop, nowEpochMillis = 9L)).isEqualTo(first)
    }

    @Test
    fun aTrailWithFollowOffIsNotArmedAndStandsItsOwnArmingDown() {
        val armed = on.opened(loop, nowEpochMillis = 5L)
        val followOff = loop.copy(autoFollowEnabled = false)

        assertThat(armed.opened(followOff, nowEpochMillis = 6L).armed).isNull()
        assertThat(on.opened(ridge, nowEpochMillis = 5L).opened(followOff, nowEpochMillis = 6L).armed?.hikeId)
            .isEqualTo(ridge.id)
    }

    @Test
    fun aRecordingIsNeverArmed() {
        assertThat(on.opened(loop.copy(isRecording = true), nowEpochMillis = 5L).armed).isNull()
    }

    @Test
    fun turningTheSwitchOffForgetsTheArmedTrail() {
        val off = on.opened(loop, nowEpochMillis = 5L).switched(on = false)

        assertThat(off.armed).isNull()
        assertThat(off.watches).isFalse()
        assertThat(off.switched(on = true).armed).isNull()
    }

    @Test
    fun locationAllTheTimeDeclinedShowsWhyAndWatchesNothing() {
        val declined = on.withAccess(BackgroundLocationAccess.WHILE_IN_USE).opened(loop, nowEpochMillis = 5L)

        assertThat(declined.armed?.hikeId).isEqualTo(loop.id)
        assertThat(declined.watches).isFalse()
        assertThat(declined.status).isEqualTo(BackgroundTrailTrackingStatus.NEEDS_LOCATION_ALL_THE_TIME)
    }

    @Test
    fun accessLoweredLaterStopsWatchingAndRaisedAgainResumes() {
        val armed = on.opened(loop, nowEpochMillis = 5L)

        val approximate = armed.withAccess(BackgroundLocationAccess.ALL_THE_TIME_APPROXIMATE)
        assertThat(approximate.watches).isFalse()
        assertThat(approximate.status).isEqualTo(BackgroundTrailTrackingStatus.NEEDS_PRECISE_LOCATION)

        val revoked = armed.withAccess(BackgroundLocationAccess.WHILE_IN_USE)
        assertThat(revoked.watches).isFalse()
        assertThat(revoked.armed).isEqualTo(armed.armed)

        assertThat(revoked.withAccess(BackgroundLocationAccess.ALL_THE_TIME).watches).isTrue()
    }

    @Test
    fun withNoTrailOpenedYetItWaitsForOne() {
        assertThat(on.status).isEqualTo(BackgroundTrailTrackingStatus.WAITING_FOR_TRAIL)
        assertThat(on.watches).isFalse()
    }

    @Test
    fun afterARebootTheStoredArmingWatchesAgainOnlyWhileAllowed() {
        val stored = requireNotNull(on.opened(loop, nowEpochMillis = 5L).armed)

        val restored = TrailArming(isSwitchOn = true, access = BackgroundLocationAccess.ALL_THE_TIME, armed = stored)
        assertThat(restored.watches).isTrue()
        assertThat(restored.withAccess(BackgroundLocationAccess.WHILE_IN_USE).watches).isFalse()
        assertThat(restored.switched(on = false).watches).isFalse()
    }

    @Test
    fun deletingTheArmedHikeForgetsIt() {
        val armed = on.opened(loop, nowEpochMillis = 5L)

        assertThat(armed.armedHikeChanged(loop.id, hike = null, nowEpochMillis = 6L).armed).isNull()
        assertThat(armed.armedHikeChanged(ridge.id, hike = null, nowEpochMillis = 6L)).isEqualTo(armed)
    }

    @Test
    fun anEditedLineIsFencedAgainAndARenameCarriedAlong() {
        val armed = on.opened(loop, nowEpochMillis = 5L)
        val edited = loop.copy(route = loop.route.drop(2))

        val refenced = armed.armedHikeChanged(loop.id, edited, nowEpochMillis = 7L)
        assertThat(refenced.armed?.routeRevision).isEqualTo(TrailWalkRecord.routeRevision(edited.route))
        assertThat(refenced.armed?.armedAtEpochMillis).isEqualTo(7L)

        val renamed = armed.armedHikeChanged(loop.id, loop.copy(customName = "Morning Loop"), nowEpochMillis = 8L)
        assertThat(renamed.armed?.title).isEqualTo("Morning Loop")
        assertThat(renamed.armed?.armedAtEpochMillis).isEqualTo(5L)

        val followOff = armed.armedHikeChanged(loop.id, loop.copy(autoFollowEnabled = false), nowEpochMillis = 8L)
        assertThat(followOff.armed).isNull()
    }

    @Test
    fun aWalkAlongTheArmedTrailSpendsTheArming() {
        val armed = on.opened(loop, nowEpochMillis = 5L)

        assertThat(armed.walkStarted(loop.id).armed).isNull()
        assertThat(armed.walkStarted(ridge.id)).isEqualTo(armed)
    }

    @Test
    fun aScreenStillOpenOnAWalkedTrailDoesNotArmItAgainButOpeningItAfreshDoes() {
        val spent = on.opened(loop, nowEpochMillis = 5L).walkStarted(loop.id)

        assertThat(spent.opened(loop.copy(customName = "Renamed"), nowEpochMillis = 6L, freshVisit = false).armed)
            .isNull()
        assertThat(spent.opened(loop, nowEpochMillis = 7L, freshVisit = true).armed?.hikeId).isEqualTo(loop.id)
    }

    @Test
    fun aTrailIsArmedAsNotSeenAwayUntilAFixPlacesTheHikerElsewhere() {
        val armed = on.opened(loop, nowEpochMillis = 5L)

        assertThat(armed.armed?.seenAway).isFalse()
        assertThat(armed.seenAway().armed?.seenAway).isTrue()
    }

    @Test
    fun anArrivalMakesTheTrailNotSeenAwayAgainSoAParkedHikerSetsOffOneConfirmation() {
        val away = on.opened(loop, nowEpochMillis = 5L).seenAway()

        val arrived = away.arrived()

        assertThat(arrived.armed?.seenAway).isFalse()
        assertThat(arrived.armed?.hikeId).isEqualTo(loop.id)
        assertThat(arrived.watches).isTrue()
    }

    @Test
    fun aWalkedTrailReopenedAtTheCarParkIsArmedAsNotSeenAway() {
        // A walk spent the arming, which had been seen away; reopening the trail where the walk ended arms it afresh.
        val walked = on.opened(loop, nowEpochMillis = 5L).seenAway().walkStarted(loop.id)

        val reopened = walked.opened(loop, nowEpochMillis = 9L, freshVisit = true)

        assertThat(reopened.armed?.seenAway).isFalse()
    }

    @Test
    fun reopeningTheArmedTrailOrEditingItsLineKeepsWhetherItWasSeenAway() {
        val away = on.opened(loop, nowEpochMillis = 5L).seenAway()
        val moved = loop.copy(route = loop.route.map { it.copy(longitude = it.longitude + 0.0005) })

        assertThat(away.opened(loop, nowEpochMillis = 9L).armed?.seenAway).isTrue()
        assertThat(away.armedHikeChanged(loop.id, moved, nowEpochMillis = 10L).armed?.seenAway).isTrue()
    }

    @Test
    fun withNotificationsOffNothingIsWatchedAndSettingsSaysWhy() {
        val armed = on.opened(loop, nowEpochMillis = 5L)
            .withAccess(
                BackgroundLocationAccess.ALL_THE_TIME,
                BackgroundAllowances(notifications = false, batteryUnrestricted = true)
            )

        assertThat(armed.watches).isFalse()
        assertThat(armed.status).isEqualTo(BackgroundTrailTrackingStatus.NEEDS_NOTIFICATIONS)
        assertThat(armed.armed?.hikeId).isEqualTo(loop.id)
    }

    @Test
    fun withBatteryUseRestrictedSettingsSaysSoRatherThanWatching() {
        val armed = on.opened(loop, nowEpochMillis = 5L)
            .withAccess(
                BackgroundLocationAccess.ALL_THE_TIME,
                BackgroundAllowances(notifications = true, batteryUnrestricted = false)
            )

        assertThat(armed.status).isEqualTo(BackgroundTrailTrackingStatus.BATTERY_RESTRICTED)
        assertThat(armed.watches).isTrue()
    }

    @Test
    fun locationIsTheFirstThingSettingsAsksFor() {
        val nothingAllowed = on.withAccess(
            BackgroundLocationAccess.WHILE_IN_USE,
            BackgroundAllowances(notifications = false, batteryUnrestricted = false)
        )

        assertThat(nothingAllowed.status).isEqualTo(BackgroundTrailTrackingStatus.NEEDS_LOCATION_ALL_THE_TIME)
    }
}
