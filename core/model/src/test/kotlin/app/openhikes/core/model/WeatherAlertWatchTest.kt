package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WeatherAlertWatchTest {
    private val minor = WeatherAlertSummary("a1", "Minor", WeatherAlertSeverity.MINOR, "https://example.com", "Met")
    private val moderate =
        WeatherAlertSummary("a2", "Moderate", WeatherAlertSeverity.MODERATE, "https://example.com", "Met")
    private val severe =
        WeatherAlertSummary("a3", "Severe Storm", WeatherAlertSeverity.SEVERE, "https://example.com", "Met")
    private val extreme =
        WeatherAlertSummary("a4", "Extreme Flood", WeatherAlertSeverity.EXTREME, "https://example.com", "Met")

    @Test
    fun worstFirstSortsDescendingBySeverityKeepingRelativeOrder() {
        val secondSevere = severe.copy(id = "a5", summary = "Severe Wind")
        val sorted = WeatherAlertSummary.worstFirst(listOf(minor, severe, extreme, moderate, secondSevere))
        assertThat(sorted.map { it.id }).containsExactly("a4", "a3", "a5", "a2", "a1").inOrder()
    }

    @Test
    fun watchInterruptsOncePerAlertAtOrAboveSevereAndSupportsPassRetraction() {
        val watch = WeatherAlertWatch()
        val alerts = WeatherAlerts.Active(listOf(minor, moderate, severe, extreme))

        // First observation returns extreme then severe, ignoring moderate/minor.
        val first = watch.observed(alerts, passId = "pass-1")
        assertThat(first.map { it.id }).containsExactly("a4", "a3").inOrder()
        assertThat(watch.hasAnnounced).isTrue()

        // Subsequent poll with the same alerts produces nothing.
        assertThat(watch.observed(alerts, passId = "pass-2")).isEmpty()

        // Retracting pass-1 makes both alerts eligible again.
        watch.retract("pass-1")
        assertThat(watch.unannounced(alerts).map { it.id }).containsExactly("a4", "a3").inOrder()
    }

    @Test
    fun aWarningOpenedFromItsNotificationIsNotAnnouncedAgainButItsUpgradeIs() {
        val watch = WeatherAlertWatch()
        watch.opened(opened(severe))

        assertThat(watch.observed(WeatherAlerts.Active(listOf(severe)))).isEmpty()
        val reissue = severe.copy(id = "a6", replacesIds = listOf("a3"))
        assertThat(watch.observed(WeatherAlerts.Active(listOf(reissue)))).isEmpty()

        val upgrade = reissue.copy(id = "a7", severity = WeatherAlertSeverity.EXTREME, replacesIds = listOf("a6"))
        assertThat(watch.observed(WeatherAlerts.Active(listOf(upgrade)))).containsExactly(upgrade)

        // Opening the notification of the earlier, lower grade afterwards takes nothing back.
        watch.opened(opened(upgrade.copy(severity = WeatherAlertSeverity.SEVERE)))
        assertThat(watch.observed(WeatherAlerts.Active(listOf(upgrade)))).isEmpty()
    }

    @Test
    fun aWarningOpenedWhileItsAnnouncementIsUnderWayStaysAnnouncedWhenThatFails() {
        val watch = WeatherAlertWatch()
        watch.observed(WeatherAlerts.Active(listOf(severe)), passId = "pass")
        watch.opened(opened(severe))
        watch.retract("pass")

        assertThat(watch.observed(WeatherAlerts.Active(listOf(severe)))).isEmpty()
    }

    @Test
    fun aForgottenWarningIsNewsAgainWhileAnotherStaysQuiet() {
        val watch = WeatherAlertWatch()
        watch.observed(WeatherAlerts.Active(listOf(severe, extreme)), passId = "pass")
        watch.forget(setOf("a3", "never seen"))
        watch.retract("another pass")

        val reissue = severe.copy(id = "a6", replacesIds = listOf("a3"))
        assertThat(watch.observed(WeatherAlerts.Active(listOf(reissue, extreme)))).containsExactly(reissue)
    }

    private fun opened(alert: WeatherAlertSummary) =
        OpenedWeatherWarning(alert, WeatherAlertOrigin(GeoCoordinate(47.674, 13.019), 1_750_000_000_000L))

    @Test
    fun alertSessionCoversOnlyActiveRecordingOrMatchingWalk() {
        val coord = GeoCoordinate(47.674, 13.019)
        val me = WeatherSubject.Me(coord)
        val trailA = WeatherSubject.Trail(coord, HikeId("a"), "Trail A")
        val trailB = WeatherSubject.Trail(coord, HikeId("b"), "Trail B")
        val place = WeatherSubject.Place(coord, "Budapest")

        assertThat(WeatherAlertSession.Browsing.covers(me)).isFalse()
        assertThat(WeatherAlertSession.Browsing.covers(trailA)).isFalse()

        assertThat(WeatherAlertSession.Recording.covers(me)).isTrue()
        assertThat(WeatherAlertSession.Recording.covers(trailA)).isFalse()
        assertThat(WeatherAlertSession.Recording.covers(place)).isFalse()

        val walkingA = WeatherAlertSession.Walking(HikeId("a"))
        assertThat(walkingA.covers(me)).isTrue()
        assertThat(walkingA.covers(trailA)).isTrue()
        assertThat(walkingA.covers(trailB)).isFalse()
        assertThat(walkingA.covers(place)).isFalse()
    }

    @Test
    fun reissueAtTheSameGradeStaysQuietButAnUpgradeInterruptsAgain() {
        val watch = WeatherAlertWatch()
        assertThat(watch.observed(WeatherAlerts.Active(listOf(severe)), passId = "p1").map { it.id })
            .containsExactly("a3")

        // The authority updates the same warning under a new identifier, same grade: not news.
        val reissue = severe.copy(id = "a3-update", replacesIds = listOf("a3"))
        assertThat(watch.observed(WeatherAlerts.Active(listOf(reissue)), passId = "p2")).isEmpty()

        // A further update chains on from the reissue, also quiet.
        val secondReissue = severe.copy(id = "a3-update-2", replacesIds = listOf("a3-update"))
        assertThat(watch.observed(WeatherAlerts.Active(listOf(secondReissue)), passId = "p3")).isEmpty()

        // Upgraded to extreme: the hiker hears about it.
        val upgrade = severe.copy(
            id = "a3-upgrade",
            severity = WeatherAlertSeverity.EXTREME,
            replacesIds = listOf("a3-update-2")
        )
        assertThat(watch.observed(WeatherAlerts.Active(listOf(upgrade)), passId = "p4").map { it.id })
            .containsExactly("a3-upgrade")
    }

    @Test
    fun retractingTheAnnouncingPassAlsoForgetsItsQuietReissues() {
        val watch = WeatherAlertWatch()
        watch.observed(WeatherAlerts.Active(listOf(severe)), passId = "p1")
        val reissue = severe.copy(id = "a3-update", replacesIds = listOf("a3"))
        assertThat(watch.observed(WeatherAlerts.Active(listOf(reissue)), passId = "p2")).isEmpty()

        // Posting the original failed: the reissue is still worth saying on the next pass.
        watch.retract("p1")
        assertThat(watch.unannounced(WeatherAlerts.Active(listOf(reissue))).map { it.id })
            .containsExactly("a3-update")
    }

    @Test
    fun upgradeAfterDowngradeInterruptsOnceAndRepeatsStayQuiet() {
        // Extreme -> Severe -> Extreme
        val extremeWatch = WeatherAlertWatch()
        val e1 = extreme.copy(id = "e1")
        val s2 = severe.copy(id = "s2", replacesIds = listOf("e1"))
        val e3 = extreme.copy(id = "e3", replacesIds = listOf("s2"))
        assertThat(extremeWatch.observed(WeatherAlerts.Active(listOf(e1)), passId = "p1").map { it.id })
            .containsExactly("e1")
        assertThat(extremeWatch.observed(WeatherAlerts.Active(listOf(s2)), passId = "p2")).isEmpty()
        assertThat(extremeWatch.observed(WeatherAlerts.Active(listOf(e3)), passId = "p3").map { it.id })
            .containsExactly("e3")
        assertThat(extremeWatch.observed(WeatherAlerts.Active(listOf(e3)), passId = "p4")).isEmpty()

        // Severe -> Moderate -> Severe
        val severeWatch = WeatherAlertWatch()
        val w1 = severe.copy(id = "w1")
        val m2 = moderate.copy(id = "m2", replacesIds = listOf("w1"))
        val w3 = severe.copy(id = "w3", replacesIds = listOf("m2"))
        assertThat(severeWatch.observed(WeatherAlerts.Active(listOf(w1)), passId = "p1").map { it.id })
            .containsExactly("w1")
        assertThat(severeWatch.observed(WeatherAlerts.Active(listOf(m2)), passId = "p2")).isEmpty()
        assertThat(severeWatch.observed(WeatherAlerts.Active(listOf(w3)), passId = "p3").map { it.id })
            .containsExactly("w3")
        assertThat(severeWatch.observed(WeatherAlerts.Active(listOf(w3)), passId = "p4")).isEmpty()
    }

    @Test
    fun updateReferencingFullChainComparesAgainstMostRecentlyRecordedIssue() {
        val watch = WeatherAlertWatch()
        val e1 = extreme.copy(id = "e1")
        val s2 = severe.copy(id = "s2", replacesIds = listOf("e1"))
        val e3OldestFirst = extreme.copy(id = "e3", replacesIds = listOf("e1", "s2"))
        assertThat(watch.observed(WeatherAlerts.Active(listOf(e1)), passId = "p1").map { it.id })
            .containsExactly("e1")
        assertThat(watch.observed(WeatherAlerts.Active(listOf(s2)), passId = "p2")).isEmpty()
        assertThat(watch.observed(WeatherAlerts.Active(listOf(e3OldestFirst)), passId = "p3").map { it.id })
            .containsExactly("e3")

        // Reverse reference order still compares against the most recently recorded issue (s4, not e3).
        val s4 = severe.copy(id = "s4", replacesIds = listOf("e3", "s2", "e1"))
        val e5NewestFirst = extreme.copy(id = "e5", replacesIds = listOf("s4", "e3", "s2", "e1"))
        assertThat(watch.observed(WeatherAlerts.Active(listOf(s4)), passId = "p4")).isEmpty()
        assertThat(watch.observed(WeatherAlerts.Active(listOf(e5NewestFirst)), passId = "p5").map { it.id })
            .containsExactly("e5")
        assertThat(watch.observed(WeatherAlerts.Active(listOf(e5NewestFirst)), passId = "p6")).isEmpty()
    }

    @Test
    fun retractingAReescalatedUpgradeMakesOnlyTheUpgradeEligibleAgain() {
        val watch = WeatherAlertWatch()
        val s1 = severe.copy(id = "s1")
        val m2 = moderate.copy(id = "m2", replacesIds = listOf("s1"))
        val s3 = severe.copy(id = "s3", replacesIds = listOf("m2"))
        assertThat(watch.observed(WeatherAlerts.Active(listOf(s1)), passId = "p1").map { it.id })
            .containsExactly("s1")
        assertThat(watch.observed(WeatherAlerts.Active(listOf(m2)), passId = "p2")).isEmpty()
        assertThat(watch.observed(WeatherAlerts.Active(listOf(s3)), passId = "p3").map { it.id })
            .containsExactly("s3")

        watch.retract("p3")
        assertThat(watch.observed(WeatherAlerts.Active(listOf(s3)), passId = "p4").map { it.id })
            .containsExactly("s3")
        assertThat(watch.observed(WeatherAlerts.Active(listOf(s3)), passId = "p5")).isEmpty()
    }

    @Test
    fun updateComparesWithTheLatestObservedGradeEvenWhenItWasNeverAnnounced() {
        val watch = WeatherAlertWatch()
        val a = severe.copy(id = "a")
        val b = minor.copy(id = "b", replacesIds = listOf("a"))
        val c = moderate.copy(id = "c", replacesIds = listOf("b"))
        val d = severe.copy(id = "d", replacesIds = listOf("a", "c"))
        assertThat(watch.observed(WeatherAlerts.Active(listOf(a)), passId = "p1").map { it.id }).containsExactly("a")
        assertThat(watch.observed(WeatherAlerts.Active(listOf(b)), passId = "p2")).isEmpty()
        assertThat(watch.observed(WeatherAlerts.Active(listOf(c)), passId = "p3")).isEmpty()
        assertThat(watch.observed(WeatherAlerts.Active(listOf(d)), passId = "p4").map { it.id }).containsExactly("d")
        assertThat(watch.observed(WeatherAlerts.Active(listOf(d)), passId = "p5")).isEmpty()
    }

    @Test
    fun aRefusedUpgradeFallsBackToTheGradeSettledBeforeIt() {
        val watch = WeatherAlertWatch()
        val a = severe.copy(id = "a")
        val b = extreme.copy(id = "b", replacesIds = listOf("a"))
        watch.observed(WeatherAlerts.Active(listOf(a)), passId = "p1")
        assertThat(watch.observed(WeatherAlerts.Active(listOf(b)), passId = "p2").map { it.id }).containsExactly("b")
        watch.retract("p2")

        // A same-grade reissue of the refused upgrade is still news; the hiker only heard severe.
        val bReissue = extreme.copy(id = "b2", replacesIds = listOf("b"))
        assertThat(watch.unannounced(WeatherAlerts.Active(listOf(bReissue))).map { it.id }).containsExactly("b2")

        // A moderate update and then severe again, naming the whole chain, interrupts once.
        val c = moderate.copy(id = "c", replacesIds = listOf("b"))
        val d = severe.copy(id = "d", replacesIds = listOf("a", "b", "c"))
        assertThat(watch.observed(WeatherAlerts.Active(listOf(c)), passId = "p3")).isEmpty()
        assertThat(watch.observed(WeatherAlerts.Active(listOf(d)), passId = "p4").map { it.id }).containsExactly("d")
        assertThat(watch.observed(WeatherAlerts.Active(listOf(d)), passId = "p5")).isEmpty()
    }

    @Test
    fun rememberedMarksStayBoundedAcrossQuietReissues() {
        val watch = WeatherAlertWatch()
        val first = severe.copy(id = "alert-0")
        assertThat(watch.observed(WeatherAlerts.Active(listOf(first)), passId = "p0").map { it.id })
            .containsExactly("alert-0")

        // Push past REMEMBERED_ALERT_LIMIT with quiet reissues: oldest mark is evicted, latest stays chained.
        for (i in 1..WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT) {
            val reissue = severe.copy(id = "alert-$i", replacesIds = listOf("alert-${i - 1}"))
            assertThat(watch.observed(WeatherAlerts.Active(listOf(reissue)), passId = "p$i")).isEmpty()
        }
        // The oldest alert was evicted to preserve the memory cap.
        assertThat(watch.unannounced(WeatherAlerts.Active(listOf(first))).map { it.id })
            .containsExactly("alert-0")
        // The most recent reissue is still remembered, so another same-grade update stays quiet.
        val latest = severe.copy(
            id = "alert-next",
            replacesIds = listOf("alert-${WeatherAlertPolicy.REMEMBERED_ALERT_LIMIT}")
        )
        assertThat(watch.observed(WeatherAlerts.Active(listOf(latest)), passId = "p-next")).isEmpty()
    }
}
