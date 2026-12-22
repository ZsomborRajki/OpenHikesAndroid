package app.openhikes.core.data

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.PlacedWeatherBadge
import app.openhikes.core.model.PostedWeatherWarning
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WalkDaylight
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlertPolicy
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherAlertWatch
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherFocus
import app.openhikes.core.model.WeatherFocusState
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherPlaceNameSource
import app.openhikes.core.model.WeatherPlaceQuestion
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.model.WeatherReadingSource
import app.openhikes.core.model.WeatherRefreshState
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherRequestReason
import app.openhikes.core.model.WeatherRequestState
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.model.touchWeatherRecency
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/**
 * Event-driven, offline-resilient [WeatherRepository] managing per-subject forecast caching,
 * non-blocking concurrent refreshes, single-deadline re-arming, and severe-weather alert watches.
 */
@Singleton
@Suppress("TooManyFunctions", "LongParameterList")
class DefaultWeatherRepository internal constructor(
    private val readingSource: WeatherReadingSource,
    private val placeNameSource: WeatherPlaceNameSource,
    private val readingStore: WeatherReadingStore,
    private val alertNotifier: WeatherAlertNotifier,
    private val launchConfigHolder: LaunchConfigHolder,
    private val clock: OpenHikesClock,
    private val appScope: CoroutineScope,
    private val policy: WeatherPollingPolicy,
    private val widgetWeatherPublisher: WidgetWeatherPublisher? = null
) : WeatherRepository {
    @Inject
    constructor(
        readingSource: WeatherReadingSource,
        placeNameSource: WeatherPlaceNameSource,
        readingStore: WeatherReadingStore,
        alertNotifier: WeatherAlertNotifier,
        launchConfigHolder: LaunchConfigHolder,
        clock: OpenHikesClock,
        @ApplicationScope appScope: CoroutineScope,
        widgetWeatherPublisher: WidgetWeatherPublisher
    ) : this(
        readingSource = readingSource,
        placeNameSource = placeNameSource,
        readingStore = readingStore,
        alertNotifier = alertNotifier,
        launchConfigHolder = launchConfigHolder,
        clock = clock,
        appScope = appScope,
        policy = WeatherPollingPolicy.Standard,
        widgetWeatherPublisher = widgetWeatherPublisher
    )

    private val started = AtomicBoolean(false)
    private val commands = Channel<WeatherCommand>(Channel.UNLIMITED)
    private val pendingSaves = Channel<StoredWeatherReading>(Channel.CONFLATED)
    private val pendingWarningSaves = Channel<PostedWeatherWarning?>(Channel.CONFLATED)
    private val pendingWidgetStates = Channel<WeatherBadgeState>(Channel.CONFLATED)

    private val badgeStateFlow = MutableStateFlow<WeatherBadgeState>(WeatherBadgeState.Idle)
    private val refreshStateFlow = MutableStateFlow(WeatherRefreshState())
    private val placedBadgeFlow = MutableStateFlow(PlacedWeatherBadge())
    private val placeQuestionFlow = MutableStateFlow<WeatherPlaceQuestion?>(null)

    private var focusState = WeatherFocusState()
    private val requestState = WeatherRequestState()
    private val cache = LinkedHashMap<String, StoredWeatherReading>()
    private val places = LinkedHashMap<String, KnownPlace>()
    private val alertWatches = LinkedHashMap<String, WeatherAlertWatch>()
    private val openedWarnings = OpenedWeatherWarnings()
    private var postedWarning: PostedWeatherWarning? = null
    private val inFlightSubjects = HashMap<String, WeatherSubject>()
    private var alertSession: WeatherAlertSession = WeatherAlertSession.Browsing

    // Bumped on every session change, so an attempt raised before a walk ended never posts for the
    // next one, even on the same trail.
    private var outingGeneration = 0L

    // Town lookups out now, by the reading source they are about; a lookup of the same place joins.
    private val placeLookups = HashMap<WeatherSubject, CompletableDeferred<Unit>>()
    private var dueJob: Job? = null
    private var hasRestored = false

    @Volatile
    private var cacheSnapshot: List<StoredWeatherReading> = emptyList()

    @Volatile
    private var placesSnapshot: Map<String, KnownPlace> = emptyMap()

    override val badgeState: StateFlow<WeatherBadgeState> = badgeStateFlow.asStateFlow()
    override val refreshState: StateFlow<WeatherRefreshState> = refreshStateFlow.asStateFlow()
    override val placedBadge: StateFlow<PlacedWeatherBadge> = placedBadgeFlow.asStateFlow()
    override val placeQuestion: StateFlow<WeatherPlaceQuestion?> = placeQuestionFlow.asStateFlow()

    override fun start() {
        if (!started.compareAndSet(false, true)) return
        appScope.launch {
            launch { drainPendingSaves(pendingSaves) { readingStore.save(it) } }
            launch { drainPendingSaves(pendingWarningSaves) { readingStore.saveWarning(it) } }
            launch { drainPendingWidgetStates() }
            restoreAndBootstrap(this)
            for (command in commands) {
                handleCommand(command, this)
            }
        }
    }

    private suspend fun drainPendingWidgetStates() {
        val publisher = widgetWeatherPublisher ?: return
        for (state in pendingWidgetStates) {
            try {
                publisher.publish(state)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
                // Keep widget weather publishing alive across transient storage failures.
            }
        }
    }

    private suspend fun <T> drainPendingSaves(pending: Channel<T>, save: suspend (T) -> Unit) {
        for (next in pending) {
            try {
                save(next)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
                // Keep the single-writer loop alive if a transient disk write fails.
            }
        }
    }

    override fun pinToHiker(coordinate: GeoCoordinate?) {
        start()
        commands.trySend(WeatherCommand.PinToHiker(coordinate))
    }

    override fun unpinFromHiker() {
        start()
        commands.trySend(WeatherCommand.UnpinFromHiker)
    }

    override fun focusOnTrail(hikeId: HikeId, name: String, coordinates: List<GeoCoordinate>) {
        val subject = WeatherSubject.trail(hikeId, name, coordinates) ?: return
        start()
        commands.trySend(WeatherCommand.Focus(subject))
    }

    override fun focusOnPlace(coordinate: GeoCoordinate, name: String) {
        start()
        commands.trySend(WeatherCommand.Focus(WeatherSubject.Place(coordinate, name)))
    }

    override fun defaultToHiker(coordinate: GeoCoordinate) {
        start()
        commands.trySend(WeatherCommand.DefaultToHiker(coordinate))
    }

    override fun hikerMoved(coordinate: GeoCoordinate) {
        start()
        commands.trySend(WeatherCommand.HikerMoved(coordinate))
    }

    override fun focusOnHiker(coordinate: GeoCoordinate) {
        start()
        commands.trySend(WeatherCommand.FocusOnHiker(coordinate))
    }

    override fun updateAlertSession(session: WeatherAlertSession) {
        start()
        commands.trySend(WeatherCommand.UpdateSession(session))
    }

    override fun refreshNow() {
        start()
        commands.trySend(WeatherCommand.RefreshNow)
    }

    override suspend fun openWarning(warning: OpenedWeatherWarning): Boolean {
        start()
        val answer = CompletableDeferred<Boolean>()
        commands.send(WeatherCommand.OpenWarning(warning, answer))
        return answer.await()
    }

    override suspend fun resolvePlaceForCurrentSubject() {
        start()
        val done = CompletableDeferred<Unit>()
        commands.send(WeatherCommand.ResolvePlace(done))
        done.await()
    }

    override fun placeForecast(place: WeatherSubject.Place): Flow<PlaceForecastState> =
        placeForecastFlow(place, readingSource, clock, { cacheSnapshot }) { command ->
            start()
            commands.trySend(command)
        }

    override suspend fun describePlace(place: WeatherSubject.Place): WeatherPlaceDescription? {
        placesSnapshot[place.key]?.takeIf { it.source == place }?.let { return it.description }
        return try {
            placeNameSource.resolvePlace(place.coordinate)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
            null
        }
    }

    override fun daylightForWalk(hikeId: HikeId, coordinate: GeoCoordinate?): WalkDaylight? = cacheSnapshot
        .filter { it.snapshot.daylight != null && it.subject.isAboutWalk(hikeId, coordinate) }
        .maxByOrNull { it.snapshot.capturedAtEpochMillis }
        ?.let { reading ->
            val daylight = reading.snapshot.daylight ?: return@let null
            val resolvedZone = placesSnapshot[reading.subject.key]
                ?.takeIf { it.source == reading.subject }
                ?.description
                ?.timeZoneId
            WalkDaylight(
                daylight = daylight,
                timeZoneId = resolvedZone ?: reading.snapshot.forecastTimeZoneId
            )
        }

    private fun handleCommand(command: WeatherCommand, loopScope: CoroutineScope) {
        when (command) {
            is WeatherCommand.PinToHiker,
            WeatherCommand.UnpinFromHiker,
            is WeatherCommand.Focus,
            is WeatherCommand.DefaultToHiker,
            is WeatherCommand.HikerMoved,
            is WeatherCommand.FocusOnHiker -> handleFocusCommand(command, loopScope)
            else -> handleSystemCommand(command, loopScope)
        }
    }

    private fun handleFocusCommand(command: WeatherCommand, loopScope: CoroutineScope) {
        when (command) {
            is WeatherCommand.PinToHiker -> {
                focusState = WeatherFocus.pinToHiker(command.coordinate)
                evaluateCurrentSubject(WeatherRequestReason.FOCUS, loopScope)
            }
            WeatherCommand.UnpinFromHiker -> {
                focusState = WeatherFocus.unpinFromHiker(focusState)
            }
            is WeatherCommand.Focus -> {
                val next = WeatherFocus.focus(focusState, command.subject)
                if (next != focusState) {
                    focusState = next
                    evaluateCurrentSubject(WeatherRequestReason.FOCUS, loopScope)
                }
            }
            is WeatherCommand.DefaultToHiker -> {
                val next = WeatherFocus.defaultToHiker(focusState, command.coordinate)
                if (next != focusState) {
                    focusState = next
                    evaluateCurrentSubject(WeatherRequestReason.MOVEMENT, loopScope)
                }
            }
            is WeatherCommand.HikerMoved -> {
                val (next, changed) = WeatherFocus.hikerMoved(
                    current = focusState,
                    coordinate = command.coordinate,
                    shownWarningsCheck = focusState.subject?.let { cache[it.key]?.effectiveAlertOrigin }
                )
                if (changed) {
                    focusState = next
                    evaluateCurrentSubject(WeatherRequestReason.MOVEMENT, loopScope)
                }
            }
            is WeatherCommand.FocusOnHiker -> {
                val (next, askedKey) = WeatherFocus.focusOnHiker(focusState, command.coordinate)
                focusState = next
                if (focusState.subject?.key == askedKey) {
                    evaluateCurrentSubject(WeatherRequestReason.ASKED, loopScope)
                }
            }
            else -> Unit
        }
    }

    private fun handleSystemCommand(command: WeatherCommand, loopScope: CoroutineScope) {
        when (command) {
            is WeatherCommand.UpdateSession -> {
                if (alertSession != command.session) {
                    alertSession = command.session
                    outingGeneration += 1
                    announceStandingAlerts(loopScope)
                }
            }
            WeatherCommand.RefreshNow -> handleRefreshNow(loopScope)
            WeatherCommand.ExpiryDue -> evaluateCurrentSubject(WeatherRequestReason.EXPIRY, loopScope)
            is WeatherCommand.Answered -> handleAnswered(command.subject, command.result, loopScope)
            is WeatherCommand.WarningsFollowed -> handleWarningsFollowed(command.subject, command.reading, loopScope)
            is WeatherCommand.OpenWarning -> handleOpenWarning(command)
            is WeatherCommand.ResolvePlace -> handleResolvePlace(command.completion, loopScope)
            is WeatherCommand.PlaceResolved -> handlePlaceResolved(command)
            is WeatherCommand.RetractAlertPass -> alertWatches[command.key]?.retract(command.passId)
            is WeatherCommand.DeliverAlert -> handleDeliverAlert(command, loopScope)
            else -> Unit
        }
    }

    private suspend fun restoreAndBootstrap(loopScope: CoroutineScope) {
        if (!hasRestored) {
            hasRestored = true
            val stored = readingStore.load()
            if (stored != null) {
                val existing = cache[stored.subject.key]
                val restored = existing ?: stored
                rememberReading(restored.snapshot, restored.subject, keepingInFront = focusState.subject?.key)
                if (badgeStateFlow.value == WeatherBadgeState.Idle) {
                    publish(WeatherBadgeState.Reading(restored.snapshot, restored.subject))
                }
            }
            restorePostedWarning()
        }
        val config = launchConfigHolder.current.value
        if (config.weatherScenarioName != null && focusState.subject == null) {
            val anchor = config.mapStart ?: DEFAULT_UI_TEST_COORDINATE
            focusState = WeatherFocus.defaultToHiker(focusState, anchor)
            evaluateCurrentSubject(WeatherRequestReason.FOCUS, loopScope)
        }
    }

    private fun handleRefreshNow(loopScope: CoroutineScope) {
        val subject = focusState.subject ?: badgeStateFlow.value.subject ?: return
        if (focusState.subject == null) {
            focusState = WeatherFocus.focus(focusState, subject)
        }
        requestState.clearBackoff(subject.key)
        evaluateCurrentSubject(WeatherRequestReason.ASKED, loopScope)
    }

    private fun handleOpenWarning(command: WeatherCommand.OpenWarning) {
        val warning = command.warning
        openedWarnings.add(warning, alertWatches.values)
        val stands = warning.standsAt(clock.nowEpochMillis(), cache.values)
        val posted = postedWarning?.warning
        if (posted == null || posted.id == warning.id) {
            keepPostedWarning(if (stands) PostedWeatherWarning(warning, isRead = true) else null)
        }
        command.answer.complete(stands)
    }

    private suspend fun restorePostedWarning() {
        val posted = readingStore.loadWarning() ?: return
        postedWarning = posted
        if (!posted.warning.standsAt(clock.nowEpochMillis())) {
            keepPostedWarning(null)
        } else if (posted.isRead) {
            openedWarnings.add(posted.warning, alertWatches.values)
        }
    }

    private fun keepPostedWarning(posted: PostedWeatherWarning?) {
        if (posted == postedWarning) return
        postedWarning = posted
        pendingWarningSaves.trySend(posted)
    }

    /**
     * Takes the notification down once a later check of the place it warns of no longer lists the
     * warning, and forgets a warning that is over.
     */
    private fun withdrawWarningNoLongerListedBy(reading: StoredWeatherReading) {
        val warning = postedWarning?.warning ?: return
        val now = clock.nowEpochMillis()
        if (warning.isListedBy(reading, now) == false) alertNotifier.withdraw()
        if (!warning.standsAt(now, listOf(reading))) keepPostedWarning(null)
    }

    private fun evaluateCurrentSubject(reason: WeatherRequestReason, loopScope: CoroutineScope) {
        val subject = focusState.subject
        if (subject == null) {
            if (focusState.isPinnedToHiker) {
                publish(WeatherBadgeState.Idle)
            }
            syncRefreshStatus()
            dueJob?.cancel()
            dueJob = null
            return
        }
        val key = subject.key
        val inFlight = inFlightSubjects[key]
        val isAsking = inFlight != null
        val effectiveReason = effectiveRequestReason(reason, subject, inFlight)
        val willRequest = requestState.shouldRequest(
            key = key,
            reason = effectiveReason,
            nowEpochMillis = clock.nowEpochMillis(),
            policy = policy,
            isAsking = isAsking
        )
        publishForFocus(subject, willRequest = willRequest || isAsking)
        if (willRequest) {
            launchFetch(subject, loopScope)
        }
        syncRefreshStatus()
        announceStandingAlerts(loopScope)
        rearmDueTimer(loopScope)
    }

    /**
     * Focusing a materially different coordinate under an existing cache key (`Me` or `Trail`)
     * behaves like movement (60-second floor rather than 15-minute freshness) so stale warnings and
     * forecasts for the old point are refreshed without firing on every GPS fix.
     */
    private fun effectiveRequestReason(
        reason: WeatherRequestReason,
        subject: WeatherSubject,
        inFlight: WeatherSubject?
    ): WeatherRequestReason {
        val anchor = inFlight ?: cache[subject.key]?.subject
        return if (reason == WeatherRequestReason.FOCUS && anchor != null && !anchor.isSameWeatherLocationAs(subject)) {
            WeatherRequestReason.MOVEMENT
        } else {
            reason
        }
    }

    private fun publishForFocus(subject: WeatherSubject, willRequest: Boolean) {
        val cached = cache[subject.key]
        when {
            cached != null -> {
                rememberReading(cached.snapshot, cached.subject, keepingInFront = subject.key)
                publish(WeatherBadgeState.Reading(cached.snapshotFor(subject), subject))
            }
            willRequest -> publish(WeatherBadgeState.Loading(subject))
            else -> publish(WeatherBadgeState.Unavailable(subject))
        }
    }

    private fun launchFetch(subject: WeatherSubject, loopScope: CoroutineScope) {
        inFlightSubjects[subject.key] = subject
        loopScope.launch {
            var forecastFirst = false
            val result = try {
                Result.success(
                    readingSource.fetchReading(subject.coordinate) { forecast ->
                        // The badge and sheet show the forecast now; its warnings follow.
                        forecastFirst = true
                        commands.trySend(WeatherCommand.Answered(subject, Result.success(forecast)))
                    }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") error: Throwable) {
                Result.failure(error)
            }
            val answered = result.getOrNull()
            if (forecastFirst && answered != null) {
                commands.trySend(WeatherCommand.WarningsFollowed(subject, answered))
            } else {
                commands.trySend(WeatherCommand.Answered(subject, result))
            }
        }
    }

    private fun handleAnswered(subject: WeatherSubject, result: Result<WeatherSnapshot>, loopScope: CoroutineScope) {
        val key = subject.key
        inFlightSubjects.remove(key, subject)
        val now = clock.nowEpochMillis()
        val inFront = focusState.subject

        result.onSuccess { answered ->
            val snapshot = answered.keepingStandingAlertsOf(
                previous = cache[key],
                coordinate = subject.coordinate,
                asOfEpochMillis = now
            )
            val stored = StoredWeatherReading(snapshot = snapshot, subject = subject)
            requestState.recordSuccess(key = key, nowEpochMillis = now, keepingInFront = inFront?.key)
            rememberReading(snapshot, subject, keepingInFront = inFront?.key)
            withdrawWarningNoLongerListedBy(stored)
            if (inFront?.key == key) {
                publish(WeatherBadgeState.Reading(stored.snapshotFor(inFront), inFront))
                if (subject.isSameWeatherLocationAs(inFront)) {
                    pendingSaves.trySend(stored)
                }
            }
        }.onFailure {
            requestState.recordFailure(key = key, nowEpochMillis = now, policy = policy, keepingInFront = inFront?.key)
            if (inFront?.key == key) {
                val cached = cache[key]
                if (cached != null) {
                    publish(WeatherBadgeState.Reading(cached.snapshotFor(inFront), inFront))
                } else {
                    publish(WeatherBadgeState.Unavailable(inFront))
                }
            }
        }
        syncRefreshStatus()
        announceStandingAlerts(loopScope)
        rearmDueTimer(loopScope)
    }

    /**
     * Fills in the warnings of a forecast already shown without them, if that forecast is still the
     * one cached for its subject; a newer reading has already replaced it otherwise. A warning check
     * that failed changes nothing: the forecast shown keeps the warnings still standing for that
     * location, or reads as not checked.
     */
    private fun handleWarningsFollowed(subject: WeatherSubject, reading: WeatherSnapshot, loopScope: CoroutineScope) {
        val alerts = reading.alerts ?: return
        val key = subject.key
        val cached = cache[key]?.takeIf {
            it.subject == subject && it.snapshot.capturedAtEpochMillis == reading.capturedAtEpochMillis
        } ?: return
        val origin = reading.alertOrigin ?: WeatherAlertOrigin(
            coordinate = subject.coordinate,
            checkedAtEpochMillis = reading.capturedAtEpochMillis
        )
        val snapshot = cached.snapshot.copy(alerts = alerts, alertOrigin = origin)
        val inFront = focusState.subject
        val stored = StoredWeatherReading(snapshot = snapshot, subject = subject)
        rememberReading(snapshot, subject, keepingInFront = inFront?.key)
        withdrawWarningNoLongerListedBy(stored)
        if (inFront?.key == key) {
            publish(WeatherBadgeState.Reading(stored.snapshotFor(inFront), inFront))
            if (subject.isSameWeatherLocationAs(inFront)) {
                pendingSaves.trySend(stored)
            }
        }
        announceStandingAlerts(loopScope)
    }

    private fun syncRefreshStatus() {
        val key = focusState.subject?.key
        val status = when {
            key == null -> WeatherRefreshStatus.IDLE
            key in inFlightSubjects -> WeatherRefreshStatus.REFRESHING
            requestState.hasPendingFailure(key) -> WeatherRefreshStatus.FAILED
            else -> WeatherRefreshStatus.IDLE
        }
        refreshStateFlow.value = WeatherRefreshState(subjectKey = key, status = status)
    }

    /**
     * Looks up the town where the badge's reading was fetched (the subject itself before a reading
     * lands). The hiker's own forecast has no town: the sheet calls it by what it is. A known town is
     * published without a round trip, and a lookup of a place already being looked up joins it, so
     * a sheet that asks as it opens and again as the first reading lands there costs one geocode.
     */
    private fun handleResolvePlace(completion: CompletableDeferred<Unit>, loopScope: CoroutineScope) {
        val subject = badgeStateFlow.value.subject?.takeIf { it !is WeatherSubject.Me }
        val source = subject?.let(::readingSourceOf)
        val lookupOut = source?.let { placeLookups[it] }
        when {
            subject == null || source == null -> completion.complete(Unit)
            places[subject.key]?.source == source -> {
                syncPlaceFlows()
                completion.complete(Unit)
            }
            lookupOut != null -> lookupOut.invokeOnCompletion { completion.complete(Unit) }
            else -> launchPlaceLookup(subject, source, completion, loopScope)
        }
    }

    private fun launchPlaceLookup(
        subject: WeatherSubject,
        source: WeatherSubject,
        completion: CompletableDeferred<Unit>,
        loopScope: CoroutineScope
    ) {
        placeLookups[source] = completion
        loopScope.launch {
            val description = try {
                placeNameSource.resolvePlace(source.coordinate)
            } catch (cancelled: CancellationException) {
                completion.complete(Unit)
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
                null
            }
            // A searched place keeps the name the hiker searched for; only its zone is borrowed.
            val normalized = if (subject is WeatherSubject.Place) {
                description?.copy(cityName = null)
            } else {
                description
            }
            commands.trySend(WeatherCommand.PlaceResolved(subject.key, source, normalized))
        }
    }

    /**
     * Keeps a town only while it still describes where the reading for its subject was fetched: an
     * answer that lands after the forecast has moved again is about a superseded reading and would
     * otherwise replace the current town.
     */
    private fun handlePlaceResolved(command: WeatherCommand.PlaceResolved) {
        val description = command.description
        val currentSource = cache[command.key]?.subject
            ?: badgeStateFlow.value.subject?.takeIf { it.key == command.key }
        if (description != null && currentSource == command.source) {
            places[command.key] = KnownPlace(source = command.source, description = description)
            places.touchWeatherRecency(
                key = command.key,
                keepingInFront = null,
                limit = WeatherRequestState.TRACKED_SUBJECT_LIMIT
            )
            placesSnapshot = places.toMap()
            syncPlaceFlows()
        }
        placeLookups.remove(command.source)?.complete(Unit)
    }

    private fun announceStandingAlerts(loopScope: CoroutineScope) {
        val current = badgeStateFlow.value as? WeatherBadgeState.Reading
        val focused = focusState.subject
        val now = clock.nowEpochMillis()
        val alerts = current?.snapshot?.standingAlertsAt(now)
        val origin = current?.snapshot?.alertOrigin
        val eligible = current != null &&
            current.subject == focused &&
            alerts != null &&
            origin != null &&
            alertSession.covers(current.subject) &&
            origin.covers(current.subject.coordinate) &&
            !current.snapshot.areAlertsStale(now, policy)
        if (!eligible) return

        val key = current.subject.key
        val watch = alertWatches.getOrPut(key) { openedWarnings.newWatch() }
        alertWatches.touchWeatherRecency(
            key = key,
            keepingInFront = null,
            limit = WeatherRequestState.TRACKED_SUBJECT_LIMIT
        )
        val passId = UUID.randomUUID().toString()
        val worst = watch.observed(alerts, passId = passId).firstOrNull() ?: return
        val placeLabel = placedBadgeFlow.value.cityName ?: current.subject.placeName
        val attempt = AlertAttempt(
            key = key,
            warning = OpenedWeatherWarning(worst, origin, placeLabel),
            passId = passId,
            outing = outingGeneration,
            openedBefore = openedWarnings.count
        )
        loopScope.launch {
            val posted = alertNotifier.notifyOrRefuse(attempt.warning) { post -> deliverIfCurrent(attempt, post) }
            if (!posted) commands.trySend(WeatherCommand.RetractAlertPass(key = key, passId = passId))
        }
    }

    /** Hands the notifier's final step to the command loop, so no state update lands between check and post. */
    private suspend fun deliverIfCurrent(attempt: AlertAttempt, post: () -> Boolean): Boolean {
        val answer = CompletableDeferred<Boolean>()
        return commands.trySend(WeatherCommand.DeliverAlert(attempt, post, answer)).isSuccess && answer.await()
    }

    /**
     * Posts only while the warning still stands for the outing that raised it. A refused post gives
     * its pass back; a stale one also announces again whatever stands now, because a walk restarted
     * meanwhile found the warning still marked by the stale pass. One the hiker has opened meanwhile
     * counts as posted: it stays marked, and rings no more.
     */
    private fun handleDeliverAlert(command: WeatherCommand.DeliverAlert, loopScope: CoroutineScope) {
        val attempt = command.attempt
        if (openedWarnings.includesSince(attempt.openedBefore, attempt.warning.alert)) {
            command.done.complete(true)
            return
        }
        val reading = badgeStateFlow.value as? WeatherBadgeState.Reading
        val current = attempt.outing == outingGeneration &&
            reading != null &&
            reading.subject == focusState.subject &&
            reading.stillWarns(attempt, alertSession, clock.nowEpochMillis(), policy)
        val delivered = current && postOrRefuse(command.post)
        command.done.complete(delivered)
        if (delivered) {
            keepPostedWarning(PostedWeatherWarning(attempt.warning))
        } else {
            alertWatches[attempt.key]?.retract(attempt.passId)
            if (!current) announceStandingAlerts(loopScope)
        }
    }

    private fun rearmDueTimer(loopScope: CoroutineScope) {
        dueJob?.cancel()
        dueJob = null
        val key = focusState.subject?.key?.takeIf { it !in inFlightSubjects }
        val dueAt = key?.let { requestState.nextEligibleEpochMillis(it, policy) } ?: return
        val delayMillis = (dueAt - clock.nowEpochMillis()).coerceAtLeast(0L)
        dueJob = loopScope.launch {
            delay(delayMillis)
            commands.trySend(WeatherCommand.ExpiryDue)
        }
    }

    private fun rememberReading(snapshot: WeatherSnapshot, subject: WeatherSubject, keepingInFront: String?) {
        cache[subject.key] = StoredWeatherReading(snapshot = snapshot, subject = subject)
        cache.touchWeatherRecency(
            key = subject.key,
            keepingInFront = keepingInFront,
            limit = WeatherRequestState.TRACKED_SUBJECT_LIMIT
        )
        cacheSnapshot = cache.values.toList()
    }

    private fun publish(next: WeatherBadgeState) {
        badgeStateFlow.value = next
        syncPlaceFlows()
        if (next !is WeatherBadgeState.Loading) {
            pendingWidgetStates.trySend(next)
        }
    }

    /**
     * Republishes the badge with the town of the place its reading was fetched, as one value (see
     * [PlacedWeatherBadge]), and what that town answers. A town looked up where an earlier reading
     * was fetched is not carried over: until the new place is looked up the sheet shows the
     * subject's own title, and the forecast's own zone.
     */
    private fun syncPlaceFlows() {
        val badge = badgeStateFlow.value
        val subject = badge.subject
        val source = subject?.let(::readingSourceOf)
        val activePlace = subject?.let { places[it.key] }?.takeIf { it.source == source }?.description
        placedBadgeFlow.value = PlacedWeatherBadge(
            badgeState = badge,
            cityName = activePlace?.cityName,
            timeZoneId = activePlace?.timeZoneId ?: badge.snapshot?.forecastTimeZoneId
        )
        placeQuestionFlow.value = subject
            ?.takeIf { it !is WeatherSubject.Me }
            ?.let { WeatherPlaceQuestion(subjectKey = it.key, readingSource = cache[it.key]?.subject) }
    }

    private fun readingSourceOf(subject: WeatherSubject): WeatherSubject = cache[subject.key]?.subject ?: subject

    companion object {
        private val DEFAULT_UI_TEST_COORDINATE = GeoCoordinate(latitude = 47.674, longitude = 13.019)
    }
}

private data class KnownPlace(val source: WeatherSubject, val description: WeatherPlaceDescription)

private sealed interface WeatherCommand {
    data class PinToHiker(val coordinate: GeoCoordinate?) : WeatherCommand
    data object UnpinFromHiker : WeatherCommand
    data class Focus(val subject: WeatherSubject) : WeatherCommand
    data class DefaultToHiker(val coordinate: GeoCoordinate) : WeatherCommand
    data class HikerMoved(val coordinate: GeoCoordinate) : WeatherCommand
    data class FocusOnHiker(val coordinate: GeoCoordinate) : WeatherCommand
    data class UpdateSession(val session: WeatherAlertSession) : WeatherCommand
    data object RefreshNow : WeatherCommand
    data object ExpiryDue : WeatherCommand
    data class Answered(val subject: WeatherSubject, val result: Result<WeatherSnapshot>) : WeatherCommand
    data class WarningsFollowed(val subject: WeatherSubject, val reading: WeatherSnapshot) : WeatherCommand
    data class OpenWarning(val warning: OpenedWeatherWarning, val answer: CompletableDeferred<Boolean>) :
        WeatherCommand
    data class ResolvePlace(val completion: CompletableDeferred<Unit>) : WeatherCommand
    data class PlaceResolved(val key: String, val source: WeatherSubject, val description: WeatherPlaceDescription?) :
        WeatherCommand
    data class RetractAlertPass(val key: String, val passId: String) : WeatherCommand
    data class DeliverAlert(
        val attempt: AlertAttempt,
        val post: () -> Boolean,
        val done: CompletableDeferred<Boolean>
    ) : WeatherCommand
}

/**
 * One announcement of [warning] for [key], raised during the outing numbered [outing], when
 * [openedBefore] warnings had been opened.
 */
private data class AlertAttempt(
    val key: String,
    val warning: OpenedWeatherWarning,
    val passId: String,
    val outing: Long,
    val openedBefore: Int
)

/** Asks the notifier for [warning], counting any failure but cancellation as a refused post. */
private suspend fun WeatherAlertNotifier.notifyOrRefuse(
    warning: OpenedWeatherWarning,
    postIfCurrent: suspend (post: () -> Boolean) -> Boolean
): Boolean = try {
    notifySevereAlert(warning, postIfCurrent)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
    false
}

/** Runs the notifier's final step on the command loop, which a throwing post must never stop. */
private fun postOrRefuse(post: () -> Boolean): Boolean = try {
    post()
} catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
    false
}

/** Whether this fresh reading, covered by [session], still carries [attempt]'s severe warning. */
private fun WeatherBadgeState.Reading.stillWarns(
    attempt: AlertAttempt,
    session: WeatherAlertSession,
    now: Long,
    policy: WeatherPollingPolicy
): Boolean {
    val origin = snapshot.alertOrigin
    val eligible = subject.key == attempt.key &&
        session.covers(subject) &&
        origin != null &&
        origin == attempt.warning.origin &&
        origin.covers(subject.coordinate) &&
        !snapshot.areAlertsStale(now, policy)
    if (!eligible) return false
    return snapshot.standingAlertsAt(now)?.summaries?.any {
        it.id == attempt.warning.id && it.severity.rank >= WeatherAlertPolicy.INTERRUPTION_THRESHOLD.rank
    } == true
}

private fun finalPlaceForecastState(
    place: WeatherSubject.Place,
    cached: StoredWeatherReading?,
    result: Result<WeatherSnapshot>
): PlaceForecastState = result.fold(
    onSuccess = { snapshot ->
        PlaceForecastState(
            badgeState = WeatherBadgeState.Reading(snapshot, place),
            refreshStatus = WeatherRefreshStatus.IDLE
        )
    },
    onFailure = {
        PlaceForecastState(
            badgeState = cached?.let { reading -> WeatherBadgeState.Reading(reading.snapshotFor(place), place) }
                ?: WeatherBadgeState.Unavailable(place),
            refreshStatus = WeatherRefreshStatus.FAILED
        )
    }
)

private fun placeForecastFlow(
    place: WeatherSubject.Place,
    readingSource: WeatherReadingSource,
    clock: OpenHikesClock,
    cache: () -> List<StoredWeatherReading>,
    send: (WeatherCommand) -> Unit
): Flow<PlaceForecastState> = flow {
    // Another subject's forecast for this very point is as good: a trail's, for a warning raised on it.
    val cached = cache()
        .filter { it.subject.key == place.key || it.subject.coordinate == place.coordinate }
        .maxByOrNull { it.snapshot.capturedAtEpochMillis }
    val initialBadgeState = cached?.let { WeatherBadgeState.Reading(it.snapshotFor(place), place) }
        ?: WeatherBadgeState.Loading(place)
    emit(PlaceForecastState(badgeState = initialBadgeState, refreshStatus = WeatherRefreshStatus.REFRESHING))
    var forecastFirst = false
    // A collector that fails while the early forecast is handed to it is not a failed request:
    // that failure goes back to it, never answered with another emission.
    var collectorFailed = false
    val result = try {
        Result.success(
            readingSource.fetchReading(place.coordinate) { forecast ->
                // Shown at once; its warnings follow (see WeatherReadingSource.fetchReading).
                forecastFirst = true
                val early = forecast.keepingStandingAlertsOf(cached, place.coordinate, clock.nowEpochMillis())
                send(WeatherCommand.Answered(place, Result.success(early)))
                try {
                    emit(
                        PlaceForecastState(
                            badgeState = WeatherBadgeState.Reading(early, place),
                            refreshStatus = WeatherRefreshStatus.IDLE
                        )
                    )
                } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
                    collectorFailed = true
                    throw failure
                }
            }
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") error: Throwable) {
        if (collectorFailed) throw error
        Result.failure(error)
    }
    val finalResult = result.map { raw ->
        raw.keepingStandingAlertsOf(cached, place.coordinate, clock.nowEpochMillis())
    }
    // The reading joins the shared cache through the command loop, which publishes it only if
    // the place is already what the badge shows.
    val rawAnswered = result.getOrNull()
    if (forecastFirst && rawAnswered != null) {
        send(WeatherCommand.WarningsFollowed(place, rawAnswered))
    } else {
        send(WeatherCommand.Answered(place, finalResult))
    }
    emit(finalPlaceForecastState(place, cached, finalResult))
}
