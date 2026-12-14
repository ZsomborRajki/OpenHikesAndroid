package app.openhikes.widget

import android.appwidget.AppWidgetManager
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailWidgetPins
import app.openhikes.core.testing.android.FakeWidgetSnapshotStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

class TrailWidgetConfiguratorTest {
    private val previousHike = hike("previous", "Previous Ridge")
    private val chosenHike = hike("chosen", "Chosen Lake Loop")
    private val clock = TestClock()
    private val snapshotStore = FakeWidgetSnapshotStore()
    private val pins = FakeTrailWidgetPins()

    @Test
    fun pinningAHikeSavesItsSnapshotThenThePinThenRedraws() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isTrue()

        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)?.title).isEqualTo("Chosen Lake Loop")
        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(chosenHike.id)
        assertThat(pins.redrawnWidgetIds()).containsExactly(WIDGET_ID)
    }

    @Test
    fun failedSnapshotWriteKeepsThePreviousPinAndSkipsTheRedraw() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        snapshotStore.failPinnedTrailWrites = true

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isFalse()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(previousHike.id)
        assertThat(pins.redrawnWidgetIds()).isEmpty()
        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)).isNull()
    }

    @Test
    fun failedPinWriteKeepsThePreviousPinAndSkipsTheRedraw() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        pins.failSaves = true

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isFalse()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(previousHike.id)
        assertThat(pins.redrawnWidgetIds()).isEmpty()
    }

    @Test
    fun failedPinWriteWhenSwitchingToFollowSelectedKeepsThePin() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        pins.failSaves = true

        assertThat(configurator.apply(WIDGET_ID, hikeId = null)).isFalse()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(previousHike.id)
    }

    @Test
    fun unreadablePinStopsBeforeAnythingChanges() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        pins.failLoads = true

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isFalse()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(previousHike.id)
        assertThat(pins.redrawnWidgetIds()).isEmpty()
    }

    @Test
    fun failedRedrawPutsThePreviousPinBack() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        pins.failRedraws = true

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isFalse()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(previousHike.id)
    }

    @Test
    fun failedRedrawWhoseRollbackAlsoFailsReportsTheStoredChoice() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        pins.failRedraws = true
        pins.failSavesAfterFailedRedraw = true

        // The new pin stays stored and is what the widget draws next, so setup must not say it kept the old one.
        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isTrue()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(chosenHike.id)
    }

    @Test
    fun retryAfterAFailedSnapshotWriteAppliesTheChoice() = runTest {
        val configurator = configurator()
        snapshotStore.failPinnedTrailWrites = true
        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isFalse()

        snapshotStore.failPinnedTrailWrites = false

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isTrue()
        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(chosenHike.id)
    }

    @Test
    fun followingTheSelectedTrailClearsThePinWithoutWritingASnapshot() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        val versionBefore = snapshotStore.snapshotVersion.value

        assertThat(configurator.apply(WIDGET_ID, hikeId = null)).isTrue()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isNull()
        assertThat(pins.redrawnWidgetIds()).containsExactly(WIDGET_ID)
        assertThat(snapshotStore.snapshotVersion.value).isEqualTo(versionBefore)
    }

    @Test
    fun aHikeDeletedBeforeItIsPinnedIsNeverPinned() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)

        assertThat(configurator.apply(WIDGET_ID, HikeId("deleted"))).isFalse()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(previousHike.id)
    }

    @Test
    fun withoutAWidgetIdOnlyTheSnapshotIsWritten() = runTest {
        val configurator = configurator()

        assertThat(configurator.apply(AppWidgetManager.INVALID_APPWIDGET_ID, chosenHike.id)).isTrue()

        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)).isNotNull()
        assertThat(pins.redrawnWidgetIds()).isEmpty()
    }

    private fun TestScope.configurator() = TrailWidgetConfigurator(
        hikeRepository = FakeHikeRepository(initialHikes = listOf(previousHike, chosenHike)),
        snapshotStore = snapshotStore,
        pins = pins,
        clock = clock,
        defaultDispatcher = StandardTestDispatcher(testScheduler)
    )

    private fun hike(id: String, title: String) = Hike(
        id = HikeId(id),
        title = title,
        dateEpochMillis = 1_750_000_000_000L,
        distanceMeters = 4_200.0,
        tintHex = "#34C759FF",
        route = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 530.0),
            RouteCoordinate(47.640, 12.870, elevationMeters = 700.0)
        )
    )

    private companion object {
        const val WIDGET_ID = 42
    }
}
