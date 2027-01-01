package app.openhikes.core.data

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.PlacedWeatherBadge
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
    private val warningNotifications = WarningNotifications(alertNotifier, readingStore, clock)
    private val inFlightSubjects = HashMap<String, WeatherSubject>()
    private val warningRechecks = WarningRechecks(readingSource, requestState, clock, policy)
    private var alertSession: WeatherAlertSession = WeatherAlertSession.Browsing
    private val walkerForecast = WalkerForecast()

    @Volatile
    private var hikeCheck: HikeWeatherCheck? = null

    // Bumped on every session change, so an attempt raised before a walk ended never posts for the
    // next one, even on the same trail.
    private var outingGeneration = 0L

    // Town lookups out now, by the reading source they are about; a lookup of the same place joins.
    private val placeLookups = HashMap<WeatherSubject, CompletableDeferred<Unit>>()
    private var dueJob: Job? = null
    private var hasRestored = false

    @Volatile
    private var cacheSnapshot: List<StoredWeatherReading> = emptyList()

    override val badgeState: StateFlow<WeatherBadgeState> = badgeStateFlow.asStateFlow()
    override val refreshState: StateFlow<WeatherRefreshState> = refreshStateFlow.asStateFlow()
    override val placedBadge: StateFlow<PlacedWeatherBadge> = placedBadgeFlow.asStateFlow()
    override val placeQuestion: StateFlow<WeatherPlaceQuestion?> = placeQuestionFlow.asStateFlow()

    override fun start() {
        if (!started.compareAndSet(false, true)) return
        appScope.launch {
            launch { pendingSaves.drainInto(readingStore::save) }
            warningNotifications.saveChangesIn(this)
            launch { widgetWeatherPublisher?.let { pendingWidgetStates.drainInto(it::publish) } }
            restoreAndBootstrap(this)
            for (command in commands) {
                handleCommand(command, this)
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

    override fun checkWith(hike: HikeWeatherCheck) {
        hikeCheck = hike
    }

    override fun resumeRequests() {
        start()
        commands.trySend(WeatherCommand.ExpiryDue)
    }

    override fun refreshNow() {
        start()
        commands.trySend(WeatherCommand.RefreshNow)
    }

    override suspend fun openWarning(warning: OpenedWeatherWarning): OpenedWeatherWarning? {
        start()
        val answer = CompletableDeferred<OpenedWeatherWarning?>()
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

    override suspend fun describePlace(place: WeatherSubject.Place): WeatherPlaceDescription? =
        resolveTown(place.coordinate)

    private suspend fun resolveTown(coordinate: GeoCoordinate): WeatherPlaceDescription? = try {
        placeNameSource.resolvePlace(coordinate)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
        null
    }

    override fun daylightForWalk(hikeId: HikeId, coordinate: GeoCoordinate?): WalkDaylight? =
        cacheSnapshot.daylightForWalk(hikeId, coordinate)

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
                val walkerMoved = walkerForecast.moved(
                    to = command.coordinate,
                    shownWarningsCheck = cache[WeatherSubject.Me.KEY]?.effectiveAlertOrigin
                )
                if (changed) {
                    focusState = next
                    evaluateCurrentSubject(WeatherRequestReason.MOVEMENT, loopScope)
                } else if (walkerMoved) {
                    askBeside(WeatherRequestReason.MOVEMENT, loopScope)
                    announceStandingAlerts(loopScope)
                    rearmDueTimer(loopScope)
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
                    // Announces what stands, and asks for a walk what the badge does not say.
                    evaluateCurrentSubject(WeatherRequestReason.EXPIRY, loopScope)
                }
            }
            WeatherCommand.RefreshNow -> handleRefreshNow(loopScope)
            WeatherCommand.ExpiryDue -> evaluateCurrentSubject(WeatherRequestReason.EXPIRY, loopScope)
            is WeatherCommand.Answered -> handleAnswered(command, loopScope)
            is WeatherCommand.WarningsFollowed -> handleWarningsFollowed(command.subject, command.reading, loopScope)
            is WeatherCommand.OpenWarning -> command.answer.complete(
                warningNotifications.onOpened(command.warning, alertWatches.values, cache.values)
            )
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
            warningNotifications.restore(alertWatches.values)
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
        val willRequest = shouldAsk(subject, reason)
        publishForFocus(subject, willRequest = willRequest || subject.key in inFlightSubjects || !mayAsk())
        if (willRequest) launchFetch(subject, loopScope) else recheckWarnings(subject, loopScope)
        askBeside(WeatherRequestReason.FOCUS, loopScope)
        syncRefreshStatus()
        announceStandingAlerts(loopScope)
        rearmDueTimer(loopScope)
    }

    private fun shouldAsk(subject: WeatherSubject, reason: WeatherRequestReason): Boolean {
        val inFlight = inFlightSubjects[subject.key]
        return requestState.shouldRequest(
            key = subject.key,
            reason = reason.effectiveFor(subject, anchor = inFlight ?: cache[subject.key]?.subject),
            nowMillis = clock.monotonicMillis(),
            policy = policy,
            // One held back stays owed, and goes out with [resumeRequests] or the next change.
            isAsking = inFlight != null || !mayAsk()
        )
    }

    private fun mayAsk(): Boolean = hikeCheck?.mayAsk != false

    private fun besideSubject(): WeatherSubject? = walkerForecast.subjectBeside(focusState, alertSession)

    /** Keeps the hiker's own forecast current beside one about somewhere else; see [WalkerForecast]. */
    private fun askBeside(reason: WeatherRequestReason, loopScope: CoroutineScope) {
        val hiker = besideSubject() ?: return
        // Counts as used, so the places looked at meanwhile never push it out.
        cache[hiker.key]?.let { rememberReading(it.snapshot, it.subject, keepingInFront = focusState.subject?.key) }
        if (shouldAsk(hiker, reason)) launchFetch(hiker, loopScope) else recheckWarnings(hiker, loopScope)
    }

    private fun recheckWarnings(subject: WeatherSubject, loopScope: CoroutineScope) {
        if (subject.key in inFlightSubjects || !mayAsk()) return
        warningRechecks.askIfDue(subject, cache[subject.key], loopScope) { asked, answered ->
            commands.trySend(WeatherCommand.WarningsFollowed(asked, answered))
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
        warningRechecks.cancel(subject.key)
        loopScope.launch {
            var forecastFirst = false
            val result = try {
                Result.success(
                    readingSource.fetchReading(subject.coordinate) { forecast ->
                        // The badge and sheet show the forecast now; its warnings follow.
                        forecastFirst = true
                        commands.trySend(
                            WeatherCommand.Answered(subject, Result.success(forecast), WarningCheck.UNDER_WAY)
                        )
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
                commands.trySend(WeatherCommand.Answered(subject, result, WarningCheck.of(answered)))
            }
        }
    }

    private fun handleAnswered(command: WeatherCommand.Answered, loopScope: CoroutineScope) {
        val (subject, result) = command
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
            requestState.recordSuccess(key = key, nowMillis = clock.monotonicMillis(), keepingInFront = inFront?.key)
            if (command.warningCheck != WarningCheck.UNDER_WAY) {
                warningRechecks.onChecked(key, isAnswered = command.warningCheck == WarningCheck.ANSWERED)
            }
            rememberReading(snapshot, subject, keepingInFront = inFront?.key)
            if (inFront?.key == key) {
                publish(WeatherBadgeState.Reading(stored.snapshotFor(inFront), inFront))
                if (subject.isSameWeatherLocationAs(inFront)) {
                    pendingSaves.trySend(stored)
                }
            }
        }.onFailure {
            requestState.recordFailure(key, clock.monotonicMillis(), policy, keepingInFront = inFront?.key)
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
        announceStandingAlerts(loopScope, cache[key]?.takeIf { result.isSuccess })
        rearmDueTimer(loopScope)
    }

    /**
     * Fills in the warnings of a forecast already shown without them, if that forecast is still the
     * one cached for its subject; a newer reading has already replaced it otherwise. A warning check
     * that failed is owed again (see [WarningRechecks]) and changes nothing shown: the forecast keeps
     * the warnings still standing for that location, or reads as not checked.
     */
    private fun handleWarningsFollowed(subject: WeatherSubject, reading: WeatherSnapshot, loopScope: CoroutineScope) {
        val key = subject.key
        val cached = cache[key]?.takeIf { it.subject == subject && it.snapshot.isSameForecastAs(reading) } ?: return
        val alerts = reading.alerts
        warningRechecks.onChecked(key, isAnswered = alerts != null)
        rearmDueTimer(loopScope)
        if (alerts == null) return
        val origin = reading.alertOrigin ?: WeatherAlertOrigin(
            coordinate = subject.coordinate,
            checkedAtEpochMillis = reading.agedFromEpochMillis
        )
        val snapshot = cached.snapshot.copy(alerts = alerts, alertOrigin = origin)
        val inFront = focusState.subject
        val stored = StoredWeatherReading(snapshot = snapshot, subject = subject)
        rememberReading(snapshot, subject, keepingInFront = inFront?.key)
        if (inFront?.key == key) {
            publish(WeatherBadgeState.Reading(stored.snapshotFor(inFront), inFront))
            if (subject.isSameWeatherLocationAs(inFront)) {
                pendingSaves.trySend(stored)
            }
        }
        announceStandingAlerts(loopScope, stored)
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
     * lands). A searched place keeps its name and the hiker's forecast has no town. A known town is
     * published without a round trip, and a lookup of a place already being looked up joins it, so
     * a sheet that asks as it opens and again as the first reading lands there costs one geocode.
     */
    private fun handleResolvePlace(completion: CompletableDeferred<Unit>, loopScope: CoroutineScope) {
        val subject = badgeStateFlow.value.subject as? WeatherSubject.Trail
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
                resolveTown(source.coordinate)
            } catch (cancelled: CancellationException) {
                completion.complete(Unit)
                throw cancelled
            }
            commands.trySend(WeatherCommand.PlaceResolved(subject.key, source, description))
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
            syncPlaceFlows()
        }
        placeLookups.remove(command.source)?.complete(Unit)
    }

    /** See [WalkerForecast.interruptingReadings]. None once the hike the weather was told of is over or another. */
    private fun interruptingReadings(): List<WeatherBadgeState.Reading> =
        if (hikeCheck?.let { it.session != alertSession } == true) {
            emptyList()
        } else {
            walkerForecast.interruptingReadings(badgeStateFlow.value, focusState, alertSession, cache)
        }

    private fun announceStandingAlerts(loopScope: CoroutineScope, checked: StoredWeatherReading? = null) {
        // Let each watch see split issues in the authority’s order before a revision inherits a tap.
        interruptingReadings().forEach { announceStandingAlerts(it, loopScope) }
        if (checked != null) warningNotifications.onChecked(checked, alertWatches.values)
    }

    private fun announceStandingAlerts(current: WeatherBadgeState.Reading, loopScope: CoroutineScope) {
        val now = clock.nowEpochMillis()
        val origin = current.currentCheck(now, policy)
        val alerts = current.snapshot.standingAlertsAt(now)
        if (origin == null || alerts == null) return

        val key = alertSession.watchKeyFor(current.subject)
        val watch = alertWatches.getOrPut(key) { warningNotifications.newWatch() }
        alertWatches.touchWeatherRecency(
            key = key,
            keepingInFront = null,
            limit = WeatherRequestState.TRACKED_SUBJECT_LIMIT
        )
        val passId = UUID.randomUUID().toString()
        val worst = watch.observed(alerts, passId = passId).firstOrNull() ?: return
        val placed = placedBadgeFlow.value
        val placeLabel = placed.cityName?.takeIf { placed.badgeState == current } ?: current.subject.placeName
        val attempt = AlertAttempt(
            key = key,
            warning = OpenedWeatherWarning(worst, origin, placeLabel),
            passId = passId,
            outing = outingGeneration,
            openedBefore = warningNotifications.openedCount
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
        if (warningNotifications.openedSince(attempt.openedBefore, attempt.warning.alert)) {
            command.done.complete(true)
            return
        }
        val now = clock.nowEpochMillis()
        val current = attempt.outing == outingGeneration &&
            interruptingReadings().any { it.stillWarns(attempt, now, policy) }
        val delivered = current && postOrRefuse(command.post)
        command.done.complete(delivered)
        if (delivered) {
            warningNotifications.onPosted(attempt.warning)
        } else {
            alertWatches[attempt.key]?.retract(attempt.passId)
            if (!current) announceStandingAlerts(loopScope)
        }
    }

    private fun rearmDueTimer(loopScope: CoroutineScope) {
        dueJob?.cancel()
        dueJob = null
        if (!mayAsk()) return
        val dueAt = listOfNotNull(focusState.subject, besideSubject())
            .filter { it.key !in inFlightSubjects }
            .flatMap { subject ->
                listOfNotNull(
                    requestState.nextEligibleMillis(subject.key, policy),
                    warningRechecks.nextMillis(subject, cache[subject.key])
                )
            }
            .minOrNull() ?: return
        val delayMillis = (dueAt - clock.monotonicMillis()).coerceAtLeast(0L)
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
     * subject's own title.
     */
    private fun syncPlaceFlows() {
        val badge = badgeStateFlow.value
        val subject = badge.subject
        val source = subject?.let(::readingSourceOf)
        val activePlace = subject?.let { places[it.key] }?.takeIf { it.source == source }?.description
        placedBadgeFlow.value = PlacedWeatherBadge(
            badgeState = badge,
            cityName = activePlace?.cityName,
            timeZoneId = badge.snapshot?.forecastTimeZoneId
        )
        placeQuestionFlow.value = subject
            ?.takeIf { it is WeatherSubject.Trail }
            ?.let { WeatherPlaceQuestion(subjectKey = it.key, readingSource = cache[it.key]?.subject) }
    }

    private fun readingSourceOf(subject: WeatherSubject): WeatherSubject = cache[subject.key]?.subject ?: subject

    companion object {
        private val DEFAULT_UI_TEST_COORDINATE = GeoCoordinate(latitude = 47.674, longitude = 13.019)
    }
}

private fun List<StoredWeatherReading>.daylightForWalk(hikeId: HikeId, coordinate: GeoCoordinate?): WalkDaylight? =
    filter { it.snapshot.daylight != null && it.subject.isAboutWalk(hikeId, coordinate) }
        .maxByOrNull { it.snapshot.capturedAtEpochMillis }
        ?.let { reading ->
            val daylight = reading.snapshot.daylight ?: return@let null
            WalkDaylight(
                daylight = daylight,
                timeZoneId = reading.snapshot.forecastTimeZoneId
            )
        }

/** Whether [other] is this forecast with its warnings filled in, and not one fetched before or after. */
private fun WeatherSnapshot.isSameForecastAs(other: WeatherSnapshot): Boolean =
    capturedAtEpochMillis == other.capturedAtEpochMillis && receivedAtEpochMillis == other.receivedAtEpochMillis

private data class KnownPlace(val source: WeatherSubject, val description: WeatherPlaceDescription)

/** What became of the warning check of a forecast that arrived. */
private enum class WarningCheck {
    UNDER_WAY,
    ANSWERED,
    FAILED;

    companion object {
        /** By the [reading] as its source gave it, before warnings known earlier are carried over. */
        fun of(reading: WeatherSnapshot?): WarningCheck = if (reading?.alerts == null) FAILED else ANSWERED
    }
}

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
    data class Answered(
        val subject: WeatherSubject,
        val result: Result<WeatherSnapshot>,
        val warningCheck: WarningCheck
    ) : WeatherCommand
    data class WarningsFollowed(val subject: WeatherSubject, val reading: WeatherSnapshot) : WeatherCommand
    data class OpenWarning(val warning: OpenedWeatherWarning, val answer: CompletableDeferred<OpenedWeatherWarning?>) :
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
 * One announcement of [warning], remembered by the watch of [key] and raised during the outing
 * numbered [outing], when [openedBefore] warnings had been opened.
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

/**
 * Focusing a materially different coordinate under an existing cache key (`Me` or `Trail`)
 * behaves like movement (60-second floor rather than 15-minute freshness) so stale warnings and
 * forecasts for the old point are refreshed without firing on every GPS fix. [anchor] is where the
 * forecast on its way, or else the cached one, was asked for.
 */
private fun WeatherRequestReason.effectiveFor(subject: WeatherSubject, anchor: WeatherSubject?): WeatherRequestReason =
    if (this == WeatherRequestReason.FOCUS && anchor != null && !anchor.isSameWeatherLocationAs(subject)) {
        WeatherRequestReason.MOVEMENT
    } else {
        this
    }

/** The warning check behind this reading, while it is fresh and covers where the reading is shown for. */
private fun WeatherBadgeState.Reading.currentCheck(now: Long, policy: WeatherPollingPolicy): WeatherAlertOrigin? =
    snapshot.alertOrigin?.takeIf { it.covers(subject.coordinate) && !snapshot.areAlertsStale(now, policy) }

/** Whether this reading, while fresh, still carries [attempt]'s severe warning. */
private fun WeatherBadgeState.Reading.stillWarns(
    attempt: AlertAttempt,
    now: Long,
    policy: WeatherPollingPolicy
): Boolean {
    if (currentCheck(now, policy) != attempt.warning.origin) return false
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
                send(WeatherCommand.Answered(place, Result.success(early), WarningCheck.UNDER_WAY))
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
        send(WeatherCommand.Answered(place, finalResult, WarningCheck.of(rawAnswered)))
    }
    emit(finalPlaceForecastState(place, cached, finalResult))
}
