package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherPlaceQuestion
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.FakeWeatherPlaceNameSource
import app.openhikes.core.testing.FakeWeatherReadingSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The town on the forecast sheet against a forecast that moves with the hiker (#193): looked up
 * again where each new reading was fetched, never shown over another place's reading, with late and
 * repeated answers, the hiker's own forecast, and a place with no town.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultWeatherRepositoryPlaceLookupTest {
    private val start = WeatherTestFixtures.THUMSEE_COORDINATE

    // About 7.8 km north of the trail's anchor: inside the trail's follow radius, in another town.
    private val further = GeoCoordinate(latitude = start.latitude + 0.07, longitude = start.longitude)
    private val clock = TestClock(WeatherTestFixtures.DEFAULT_NOW_MILLIS)
    private val trailId = HikeId("h-1")

    @Test
    fun aMovedForecastIsNeverPairedWithThePreviousTown() = runTest {
        val secondReading = CompletableDeferred<Unit>()
        val source = FakeWeatherReadingSource { coordinate ->
            if (coordinate == further) {
                secondReading.await()
                WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis(), temperatureCelsius = 4.0)
            } else {
                WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis(), temperatureCelsius = 12.0)
            }
        }
        val names = FakeWeatherPlaceNameSource { coordinate ->
            WeatherPlaceDescription(cityName = if (coordinate == start) "Bad Reichenhall" else "Piding")
        }
        val repo = repository(source, names)
        repo.focusOnTrail(trailId, "Thumsee Loop", listOf(start))
        runCurrent()
        repo.resolvePlaceForCurrentSubject()
        assertThat(repo.placedBadge.value.cityName).isEqualTo("Bad Reichenhall")
        val firstQuestion = repo.placeQuestion.value

        val seen = mutableListOf<Pair<Double?, String?>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.placedBadge.collect { seen += it.badgeState.snapshot?.temperatureCelsius to it.cityName }
        }

        moveAndWaitOutTheRequestFloor(repo, further)
        assertThat(source.requestedCoordinates.last()).isEqualTo(further)
        // The badge already follows the hiker, but its reading is still the first town's.
        assertThat(repo.placeQuestion.value).isEqualTo(firstQuestion)
        assertThat(repo.placedBadge.value.cityName).isEqualTo("Bad Reichenhall")

        secondReading.complete(Unit)
        runCurrent()

        // While the new town is looked up the sheet has the trail's own title, never the old town.
        val moved = repo.placedBadge.value
        assertThat(moved.badgeState.snapshot?.temperatureCelsius).isWithin(1e-6).of(4.0)
        assertThat(moved.cityName).isNull()
        assertThat(moved.timeZoneId).isEqualTo(WeatherTestFixtures.BERLIN_ZONE)
        assertThat(seen).doesNotContain(4.0 to "Bad Reichenhall")
        assertThat(repo.placeQuestion.value?.readingSource?.coordinate).isEqualTo(further)

        repo.resolvePlaceForCurrentSubject()
        assertThat(repo.placedBadge.value.cityName).isEqualTo("Piding")
        assertThat(names.requestedCoordinates).containsExactly(start, further).inOrder()
    }

    @Test
    fun aLateTownForASupersededReadingIsIgnored() = runTest {
        val firstTown = CompletableDeferred<Unit>()
        val source = FakeWeatherReadingSource { WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis()) }
        val names = FakeWeatherPlaceNameSource { coordinate ->
            if (coordinate == start) {
                firstTown.await()
                WeatherPlaceDescription(cityName = "Bad Reichenhall")
            } else {
                WeatherPlaceDescription(cityName = "Piding")
            }
        }
        val repo = repository(source, names)
        repo.focusOnTrail(trailId, "Thumsee Loop", listOf(start))
        runCurrent()
        val firstLookup = backgroundScope.launch { repo.resolvePlaceForCurrentSubject() }
        runCurrent()

        moveAndWaitOutTheRequestFloor(repo, further)
        repo.resolvePlaceForCurrentSubject()
        assertThat(repo.placedBadge.value.cityName).isEqualTo("Piding")

        firstTown.complete(Unit)
        runCurrent()
        firstLookup.join()
        assertThat(repo.placedBadge.value.cityName).isEqualTo("Piding")
        // Asking again where the forecast now is needs no second round trip.
        repo.resolvePlaceForCurrentSubject()
        assertThat(repo.placedBadge.value.cityName).isEqualTo("Piding")
        assertThat(names.requestedCoordinates).containsExactly(start, further).inOrder()
    }

    @Test
    fun aSheetOpenedBeforeTheFirstReadingAsksOnceAndRepeatReadingsThereAskNothing() = runTest {
        val firstReading = CompletableDeferred<Unit>()
        val town = CompletableDeferred<Unit>()
        val source = FakeWeatherReadingSource {
            firstReading.await()
            WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis())
        }
        val names = FakeWeatherPlaceNameSource {
            town.await()
            WeatherPlaceDescription(cityName = "Bad Reichenhall")
        }
        val repo = repository(source, names)
        repo.focusOnTrail(trailId, "Thumsee Loop", listOf(start))
        runCurrent()
        assertThat(repo.badgeState.value).isInstanceOf(WeatherBadgeState.Loading::class.java)
        assertThat(repo.placeQuestion.value).isEqualTo(WeatherPlaceQuestion("trail:h-1", readingSource = null))
        val asOpened = backgroundScope.launch { repo.resolvePlaceForCurrentSubject() }
        runCurrent()

        // The first reading lands where the sheet already asked: the question moves, and the
        // lookup it restarts joins the one out rather than sending the same one again.
        firstReading.complete(Unit)
        runCurrent()
        assertThat(repo.placeQuestion.value?.readingSource).isNotNull()
        val asLanded = backgroundScope.launch { repo.resolvePlaceForCurrentSubject() }
        runCurrent()
        town.complete(Unit)
        runCurrent()
        asOpened.join()
        asLanded.join()
        assertThat(repo.placedBadge.value.cityName).isEqualTo("Bad Reichenhall")
        assertThat(names.requestedCoordinates).containsExactly(start)

        // A scheduled refresh where the last reading was fetched keeps the town and the question.
        val question = repo.placeQuestion.value
        clock.advanceBy(Duration.ofMinutes(16))
        advanceTimeBy(Duration.ofMinutes(16).toMillis())
        runCurrent()
        assertThat(source.requestedCoordinates).hasSize(2)
        assertThat(repo.placeQuestion.value).isEqualTo(question)
        assertThat(repo.placedBadge.value.cityName).isEqualTo("Bad Reichenhall")
        repo.resolvePlaceForCurrentSubject()
        assertThat(names.requestedCoordinates).containsExactly(start)
    }

    @Test
    fun aSearchedPlaceKeepsItsNameAndGetsItsTimeZoneWithoutAGeocoderRequest() = runTest {
        val source = FakeWeatherReadingSource { WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis()) }
        val names = FakeWeatherPlaceNameSource { WeatherPlaceDescription("Nearby town") }
        val repo = repository(source, names)
        repo.focusOnPlace(start, "Lake")
        runCurrent()

        repo.resolvePlaceForCurrentSubject()
        assertThat(names.requestedCoordinates).isEmpty()
        assertThat(repo.placeQuestion.value).isNull()
        assertThat(repo.placedBadge.value.timeZoneId).isEqualTo(WeatherTestFixtures.BERLIN_ZONE)
        assertThat(repo.placedBadge.value.badgeState.subject?.placeName).isEqualTo("Lake")
    }

    @Test
    fun theHikersOwnForecastAndAPlaceWithNoTownKeepTheirTitle() = runTest {
        val source = FakeWeatherReadingSource { WeatherTestFixtures.snapshot(nowEpochMillis = clock.nowEpochMillis()) }
        // No town here: open hillside, or a geocoder the network policy kept from asking.
        val names = FakeWeatherPlaceNameSource { null }
        val repo = repository(source, names)

        repo.pinToHiker(start)
        runCurrent()
        assertThat(repo.badgeState.value.subject).isInstanceOf(WeatherSubject.Me::class.java)
        assertThat(repo.placeQuestion.value).isNull()
        repo.resolvePlaceForCurrentSubject()
        repo.hikerMoved(further)
        clock.advanceBy(Duration.ofMinutes(2))
        advanceTimeBy(Duration.ofMinutes(2).toMillis())
        runCurrent()
        assertThat(repo.placeQuestion.value).isNull()
        assertThat(names.requestedCoordinates).isEmpty()

        repo.unpinFromHiker()
        repo.focusOnTrail(trailId, "Thumsee Loop", listOf(start))
        runCurrent()
        repo.resolvePlaceForCurrentSubject()
        assertThat(repo.placedBadge.value.cityName).isNull()
        assertThat(repo.placedBadge.value.badgeState.subject?.placeName).isEqualTo("Thumsee Loop")
        assertThat(names.requestedCoordinates).containsExactly(start)
    }

    private fun TestScope.moveAndWaitOutTheRequestFloor(repo: DefaultWeatherRepository, to: GeoCoordinate) {
        repo.hikerMoved(to)
        runCurrent()
        clock.advanceBy(Duration.ofMinutes(2))
        advanceTimeBy(Duration.ofMinutes(2).toMillis())
        runCurrent()
    }

    private fun TestScope.repository(source: FakeWeatherReadingSource, names: FakeWeatherPlaceNameSource) =
        DefaultWeatherRepository(
            readingSource = source,
            placeNameSource = names,
            readingStore = NoStore,
            alertNotifier = NoNotifier,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = clock,
            appScope = backgroundScope,
            policy = WeatherPollingPolicy.Standard
        )

    private object NoStore : WeatherReadingStore {
        override suspend fun load(): StoredWeatherReading? = null
        override suspend fun save(reading: StoredWeatherReading) = Unit
    }

    private object NoNotifier : WeatherAlertNotifier {
        override suspend fun notifySevereAlert(
            warning: OpenedWeatherWarning,
            postIfCurrent: suspend (post: () -> Boolean) -> Boolean
        ): Boolean = true
    }
}
