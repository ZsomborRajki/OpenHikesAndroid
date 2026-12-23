package app.openhikes.wear.record

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.DistanceUnit.IMPERIAL
import app.openhikes.core.model.DistanceUnit.METRIC
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchPhoneSettings
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailRepository
import app.openhikes.wear.trail.watchTrail
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** On Robolectric for the region's unit alone, which is Android's ICU. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class PhoneDistanceUnitSourceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val defaultLocale = Locale.getDefault()
    private val trailStore = InMemoryWatchTrailStore()

    /** The watch's region is metric, so miles in a test are the phone's. */
    @Before
    fun aMetricRegion() = Locale.setDefault(Locale.GERMANY)

    @After
    fun restoreDefaultLocale() = Locale.setDefault(defaultLocale)

    /** One run of the watch app, over the storage the runs before it left. */
    private inner class Run(private val scope: TestScope, file: File = File(folder.root, "phone-distance-unit")) {
        private val link = FakeWearableMessageLink()
        private val clock = TestClock()
        private val trails = WatchTrailRepository(link, trailStore, clock, scope.backgroundScope)
        private val phone = PhoneRecordingRepository(link, clock, scope.backgroundScope)
        val source =
            PhoneDistanceUnitSource(
                file,
                trails,
                phone,
                StandardTestDispatcher(scope.testScheduler),
                scope.backgroundScope
            )

        val unit: DistanceUnit?
            get() {
                scope.runCurrent()
                return source.unit.value
            }

        fun settings(unit: DistanceUnit?) = source.receive(
            WearableMessage(
                "phone",
                WatchLinkPaths.SETTINGS,
                WatchLinkCodec.encodeSettings(WatchPhoneSettings(true, junctionWarningsEnabled = true, unit))
            )
        )

        fun trail(unit: DistanceUnit, sentAt: Long) = trails.receive(
            WearableMessage(
                "phone",
                WatchLinkPaths.TRAIL,
                checkNotNull(WatchLinkCodec.encodeTrail(watchTrail(sentAt = sentAt).copy(distanceUnit = unit)))
            )
        )

        fun reading(
            unit: DistanceUnit,
            at: Long,
            state: WatchPhoneRecordingState = WatchPhoneRecordingState.RECORDING
        ) = phone.receive(
            WearableMessage(
                "phone",
                WatchLinkPaths.RECORDING,
                WatchLinkCodec.encodeRecording(
                    WatchPhoneRecording(state = state, distanceUnit = unit, updatedAtEpochMillis = at)
                )
            )
        )
    }

    /** What the watch showed before the phone's settings said the unit: the old trail's, always. */
    @Test
    fun aNewerImperialReadingOutranksAMetricTrail() = runTest {
        val run = Run(this)
        run.trail(METRIC, sentAt = 1_000L)
        assertThat(run.unit).isEqualTo(METRIC)

        run.reading(IMPERIAL, at = 2_000L)

        assertThat(run.unit).isEqualTo(IMPERIAL)
        assertThat(run.source.current()).isEqualTo(IMPERIAL)
    }

    @Test
    fun aNewerTrailOutranksAnOldReadingAndAnIdleReadingSaysNothing() = runTest {
        val run = Run(this)
        run.reading(METRIC, at = 1_000L)
        run.trail(IMPERIAL, sentAt = 2_000L)
        assertThat(run.unit).isEqualTo(IMPERIAL)

        run.reading(METRIC, at = 3_000L, state = WatchPhoneRecordingState.IDLE)
        assertThat(run.unit).isEqualTo(IMPERIAL)
    }

    @Test
    fun theSettingsUnitOutranksTheReadingsAndTheTrails() = runTest {
        val run = Run(this)
        run.settings(IMPERIAL)
        run.trail(METRIC, sentAt = 2_000L)
        run.reading(METRIC, at = 3_000L)
        assertThat(run.unit).isEqualTo(IMPERIAL)

        run.settings(METRIC)
        assertThat(run.unit).isEqualTo(METRIC)
    }

    @Test
    fun theUnitIsKeptForTheNextRun() = runTest {
        val first = Run(this)
        first.settings(IMPERIAL)
        assertThat(first.unit).isEqualTo(IMPERIAL)
        assertThat(Run(this).unit).isEqualTo(IMPERIAL)

        first.settings(METRIC)
        runCurrent()
        assertThat(Run(this).unit).isEqualTo(METRIC)
        assertThat(folder.root.list()).asList().containsExactly("phone-distance-unit")
    }

    /** A phone app from before the unit, as after its update was taken back: the unit is not reset. */
    @Test
    fun aMessageWithoutAUnitLeavesTheOneLastHeard() = runTest {
        val run = Run(this)
        run.settings(IMPERIAL)
        run.settings(null)

        assertThat(run.unit).isEqualTo(IMPERIAL)
        assertThat(Run(this).unit).isEqualTo(IMPERIAL)
    }

    /** The trails are read for it, though nobody has opened the app in this run. */
    @Test
    fun aPhoneFromBeforeTheUnitIsKnownByItsKeptTrailAfterARestart() = runTest {
        trailStore.stored = WatchTrailShelf().accept(watchTrail().copy(distanceUnit = IMPERIAL), nowEpochMillis = 1L)
            .first

        assertThat(Run(this).unit).isEqualTo(IMPERIAL)
    }

    @Test
    fun aWatchThatNeverHeardFromAPhoneShowsItsRegionsUnit() = runTest {
        assertThat(Run(this).unit).isEqualTo(METRIC)

        Locale.setDefault(Locale.US)
        assertThat(Run(this).unit).isEqualTo(IMPERIAL)
    }

    @Test
    fun theUnitIsWaitedForUntilWhatWasKeptIsRead() = runTest {
        Run(this).apply { settings(IMPERIAL) }.unit
        val run = Run(this)
        val settled = async { run.source.settled() }
        assertThat(run.source.unit.value).isNull()
        assertThat(run.source.current()).isEqualTo(METRIC)

        assertThat(settled.await()).isEqualTo(IMPERIAL)
        assertThat(run.source.current()).isEqualTo(IMPERIAL)
    }

    @Test
    fun aFileThatDoesNotReadAsAUnitIsAsIfThePhoneHadNotSaid() = runTest {
        File(folder.root, "phone-distance-unit").writeText("IMPER")

        assertThat(Run(this).unit).isEqualTo(METRIC)
    }

    @Test
    fun aUnitThatCannotBeKeptStillCountsForThisRun() = runTest {
        val run = Run(this, file = File(folder.root, "missing/phone-distance-unit"))

        run.settings(IMPERIAL)

        assertThat(run.unit).isEqualTo(IMPERIAL)
    }
}
