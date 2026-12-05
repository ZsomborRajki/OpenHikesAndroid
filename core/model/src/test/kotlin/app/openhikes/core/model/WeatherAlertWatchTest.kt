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
}
