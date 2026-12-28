package app.openhikes.core.testing.android

import app.openhikes.core.data.WeatherAlertNotifier
import app.openhikes.core.data.WeatherReadingStore
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.PlacedWeatherBadge
import app.openhikes.core.model.PostedWeatherWarning
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WalkDaylight
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherPlaceQuestion
import app.openhikes.core.model.WeatherRefreshState
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSubject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * Deterministic [WeatherRepository] fake for ViewModel and shell tests.
 */
@Suppress("TooManyFunctions")
class FakeWeatherRepository(initialBadgeState: WeatherBadgeState = WeatherBadgeState.Idle) : WeatherRepository {
    val badgeStateFlow = MutableStateFlow(initialBadgeState)
    val refreshStateFlow = MutableStateFlow(WeatherRefreshState())

    /** The badge with its town; [publish] keeps it in step with [badgeStateFlow]. */
    val placedBadgeFlow = MutableStateFlow(placed(initialBadgeState))

    /** What the town answers; [publish] moves it as the real repository does unless told otherwise. */
    val placeQuestionFlow = MutableStateFlow(questionFor(initialBadgeState))

    var startCalls = 0
    val pinnedCoordinates = mutableListOf<GeoCoordinate?>()
    var unpinCalls = 0
    val focusedTrails = mutableListOf<Triple<HikeId, String, List<GeoCoordinate>>>()
    val focusedPlaces = mutableListOf<Pair<GeoCoordinate, String>>()
    val defaultHikerCoordinates = mutableListOf<GeoCoordinate>()
    val movedHikerCoordinates = mutableListOf<GeoCoordinate>()
    val askedHikerCoordinates = mutableListOf<GeoCoordinate>()
    val alertSessions = mutableListOf<WeatherAlertSession>()
    var refreshCalls = 0
    var resolvePlaceCalls = 0
    var walkDaylightProvider: (HikeId, GeoCoordinate?) -> WalkDaylight? = { _, _ -> null }

    override val badgeState: StateFlow<WeatherBadgeState> = badgeStateFlow.asStateFlow()
    override val refreshState: StateFlow<WeatherRefreshState> = refreshStateFlow.asStateFlow()
    override val placedBadge: StateFlow<PlacedWeatherBadge> = placedBadgeFlow.asStateFlow()
    override val placeQuestion: StateFlow<WeatherPlaceQuestion?> = placeQuestionFlow.asStateFlow()

    /**
     * Shows [badgeState] with [cityName] and [timeZoneId], as the repository publishes them together.
     * [readingSource] is where the reading was fetched, the subject itself unless a test says so.
     */
    fun publish(
        badgeState: WeatherBadgeState,
        cityName: String? = null,
        timeZoneId: String? = badgeState.snapshot?.forecastTimeZoneId,
        readingSource: WeatherSubject? = badgeState.subject?.takeIf { badgeState.snapshot != null }
    ) {
        badgeStateFlow.value = badgeState
        placedBadgeFlow.value = PlacedWeatherBadge(badgeState, cityName, timeZoneId)
        placeQuestionFlow.value = questionFor(badgeState, readingSource)
    }

    override fun start() {
        startCalls += 1
    }

    override fun pinToHiker(coordinate: GeoCoordinate?) {
        pinnedCoordinates.add(coordinate)
    }

    override fun unpinFromHiker() {
        unpinCalls += 1
    }

    override fun focusOnTrail(hikeId: HikeId, name: String, coordinates: List<GeoCoordinate>) {
        focusedTrails.add(Triple(hikeId, name, coordinates))
    }

    override fun focusOnPlace(coordinate: GeoCoordinate, name: String) {
        focusedPlaces.add(coordinate to name)
    }

    override fun defaultToHiker(coordinate: GeoCoordinate) {
        defaultHikerCoordinates.add(coordinate)
    }

    override fun hikerMoved(coordinate: GeoCoordinate) {
        movedHikerCoordinates.add(coordinate)
    }

    override fun focusOnHiker(coordinate: GeoCoordinate) {
        askedHikerCoordinates.add(coordinate)
    }

    override fun updateAlertSession(session: WeatherAlertSession) {
        alertSessions.add(session)
    }

    override fun refreshNow() {
        refreshCalls += 1
    }

    /** Warnings opened from their notification, in order, and what still stands. */
    val openedWarnings = mutableListOf<OpenedWeatherWarning>()
    var openWarningAnswer: suspend (OpenedWeatherWarning) -> OpenedWeatherWarning? = { it }

    override suspend fun openWarning(warning: OpenedWeatherWarning): OpenedWeatherWarning? {
        openedWarnings += warning
        return openWarningAnswer(warning)
    }

    override suspend fun resolvePlaceForCurrentSubject() {
        resolvePlaceCalls += 1
    }

    override fun daylightForWalk(hikeId: HikeId, coordinate: GeoCoordinate?): WalkDaylight? =
        walkDaylightProvider(hikeId, coordinate)

    /** Places a forecast sheet asked for, in order. */
    val placeForecastRequests = mutableListOf<WeatherSubject.Place>()

    /** Single-emission answer for [placeForecast]; unavailable unless a test sets it or [placeForecastFlow]. */
    var placeForecastAnswer: (WeatherSubject.Place) -> PlaceForecastState = {
        PlaceForecastState(
            badgeState = WeatherBadgeState.Unavailable(it),
            refreshStatus = WeatherRefreshStatus.FAILED
        )
    }

    /** Optional multi-emission stream for [placeForecast]. */
    var placeForecastFlow: ((WeatherSubject.Place) -> Flow<PlaceForecastState>)? = null

    var placeDescription: WeatherPlaceDescription? = null

    override fun placeForecast(place: WeatherSubject.Place): Flow<PlaceForecastState> = flow {
        placeForecastRequests += place
        val customFlow = placeForecastFlow
        if (customFlow != null) {
            emitAll(customFlow(place))
        } else {
            emit(placeForecastAnswer(place))
        }
    }

    override suspend fun describePlace(place: WeatherSubject.Place): WeatherPlaceDescription? = placeDescription
}

private fun placed(badgeState: WeatherBadgeState) =
    PlacedWeatherBadge(badgeState = badgeState, timeZoneId = badgeState.snapshot?.forecastTimeZoneId)

private fun questionFor(
    badgeState: WeatherBadgeState,
    readingSource: WeatherSubject? = badgeState.subject?.takeIf { badgeState.snapshot != null }
): WeatherPlaceQuestion? = badgeState.subject
    ?.takeIf { it !is WeatherSubject.Me }
    ?.let { WeatherPlaceQuestion(subjectKey = it.key, readingSource = readingSource) }

/**
 * In-memory [WeatherReadingStore] fake for repository tests.
 */
class FakeWeatherReadingStore(var stored: StoredWeatherReading? = null) : WeatherReadingStore {
    var loadCalls = 0
    var saveCalls = 0
    var storedWarning: PostedWeatherWarning? = null

    override suspend fun load(): StoredWeatherReading? {
        loadCalls += 1
        return stored
    }

    override suspend fun save(reading: StoredWeatherReading) {
        saveCalls += 1
        stored = reading
    }

    override suspend fun loadWarning(): PostedWeatherWarning? = storedWarning

    override suspend fun saveWarning(posted: PostedWeatherWarning?) {
        storedWarning = posted
    }
}

/**
 * Deterministic [WeatherAlertNotifier] fake capturing severe-weather notification attempts.
 */
class FakeWeatherAlertNotifier(var shouldSucceed: Boolean = true) : WeatherAlertNotifier {
    val postedAlerts = mutableListOf<Pair<WeatherAlertSummary, String?>>()

    /** The warning whose notification is up; a test that opens or dismisses it sets `null`. */
    var showing: OpenedWeatherWarning? = null

    /** Runs where the real notifier reads its settings, before it asks whether the warning is still current. */
    var beforePosting: () -> Unit = {}

    override suspend fun notifySevereAlert(
        warning: OpenedWeatherWarning,
        postIfCurrent: suspend (post: () -> Boolean) -> Boolean
    ): Boolean {
        beforePosting()
        return postIfCurrent {
            postedAlerts.add(warning.alert to warning.placeName)
            if (shouldSucceed) showing = warning
            shouldSucceed
        }
    }

    override fun update(warning: OpenedWeatherWarning) {
        if (showing != null) showing = warning
    }

    override fun withdraw() {
        showing = null
    }
}
