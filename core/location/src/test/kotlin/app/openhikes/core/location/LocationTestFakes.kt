package app.openhikes.core.location

import android.app.Notification
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.RecordingTitle
import app.openhikes.core.data.FinalizedRecording
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GapDistanceEvidence
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLocalState
import app.openhikes.core.model.HikeMapRoute
import app.openhikes.core.model.HikeReminder
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingMotionState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteStyleUpdate
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.SettledRecordingStop
import app.openhikes.core.model.ThermalSeverity
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkDaylight
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.TestClock
import java.io.IOException
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

@Singleton
internal class LocalFakeLocationFeed(clock: OpenHikesClock) : LocationFeed {
    @Inject
    constructor() : this(TestClock())

    private val permissionFlow = MutableStateFlow(LocationPermissionStatus.GRANTED_FINE)
    private val fixesFlow = MutableSharedFlow<LocationFix>(extraBufferCapacity = 64)
    private val activeProfileFlow = MutableStateFlow<RecordingEnergyProfile?>(null)
    private val switch = LocationSwitch(clock)

    override val permissionStatus: StateFlow<LocationPermissionStatus> = permissionFlow.asStateFlow()
    override val fixes: Flow<LocationFix> = fixesFlow.asSharedFlow()
    override val activeProfile: StateFlow<RecordingEnergyProfile?> = activeProfileFlow.asStateFlow()
    override val isLocationOff: StateFlow<Boolean> = switch.isOff
    override val locationOffAtElapsedMillis: StateFlow<Long?> = switch.offAtElapsedMillis

    /** The phone's Location switch; off, a registration is taken all the same, as Android takes it. */
    var isLocationOn: Boolean = true
        set(value) {
            field = value
            if (activeProfileFlow.value != null) switch.stands(isOff = !value)
        }

    var stopCount: Int = 0
        private set

    fun setPermission(status: LocationPermissionStatus) {
        permissionFlow.value = status
    }

    /** Whether [fixes] have to stay on the phone, as those of an arrival being confirmed do. */
    var fixesAreKeptOnPhone: Boolean = false

    override fun mayLeavePhone(fix: LocationFix): Boolean = !fixesAreKeptOnPhone

    suspend fun emitFix(fix: LocationFix) {
        fixesFlow.emit(switch.marked(fix))
    }

    var startRegistrationResult: (RecordingEnergyProfile) -> LocationRegistrationResult =
        { LocationRegistrationResult.Registered }
    var updateRegistrationResult: (RecordingEnergyProfile) -> LocationRegistrationResult =
        { LocationRegistrationResult.Registered }

    override fun refreshPermissionStatus() = Unit

    override fun startUpdates(profile: RecordingEnergyProfile): LocationRegistrationResult =
        register(profile, startRegistrationResult(profile))

    override fun updateProfile(profile: RecordingEnergyProfile): LocationRegistrationResult =
        register(profile, updateRegistrationResult(profile))

    private fun register(
        profile: RecordingEnergyProfile,
        answer: LocationRegistrationResult
    ): LocationRegistrationResult {
        val result = if (answer.isTaken && !isLocationOn) LocationRegistrationResult.LocationOff else answer
        activeProfileFlow.value = if (result.isTaken) profile else null
        if (result.isTaken) switch.stands(isOff = !isLocationOn) else switch.isNotWatched()
        return result
    }

    override fun stopUpdates() {
        stopCount += 1
        activeProfileFlow.value = null
        switch.isNotWatched()
    }
}

@Singleton
internal class LocalFakeMotionFeed @Inject constructor() : MotionFeed {
    private val state = MutableStateFlow(RecordingMotionState.UNKNOWN)
    override val motionState: StateFlow<RecordingMotionState> = state.asStateFlow()
    var isRunning: Boolean = false
        private set

    override fun start() {
        isRunning = true
    }

    override fun stop() {
        isRunning = false
        state.value = RecordingMotionState.UNKNOWN
    }
}

@Singleton
internal class LocalFakeBarometerFeed @Inject constructor() : BarometerFeed {
    private val relativeFlow = MutableStateFlow<Double?>(null)
    override val relativeAltitudeMeters: StateFlow<Double?> = relativeFlow.asStateFlow()
    override var isAvailable: Boolean = true

    var startCount: Int = 0
        private set
    var stopCount: Int = 0
        private set
    var isRunning: Boolean = false
        private set

    fun emitRelativeMeters(value: Double) {
        relativeFlow.value = value
    }

    override fun start() {
        startCount += 1
        isRunning = true
        relativeFlow.value = null
    }

    override fun stop() {
        stopCount += 1
        isRunning = false
        relativeFlow.value = null
    }
}

@Singleton
internal class LocalFakeDistanceEvidenceSource @Inject constructor() : RecordingDistanceEvidenceSource {
    var provider: (Long, Long) -> Double? = { _, _ -> null }

    override fun track(sessionId: String?, collecting: Boolean) = Unit

    override suspend fun gapDistances(
        sessionId: String,
        points: List<RecordingPoint>,
        legs: List<Int>
    ): Map<Int, GapDistanceEvidence> = buildMap {
        for (leg in legs) {
            provider(points[leg - 1].timestampEpochMillis, points[leg].timestampEpochMillis)?.let {
                put(leg, GapDistanceEvidence.exact(it))
            }
        }
    }
}

@Singleton
internal class LocalFakeDevicePowerMonitor @Inject constructor() : DevicePowerMonitor {
    private val state = MutableStateFlow(DevicePowerState())
    override val powerState: Flow<DevicePowerState> = state.asStateFlow()
    override fun currentState(): DevicePowerState = state.value

    fun setPowerState(isPowerSaveMode: Boolean, thermalSeverity: ThermalSeverity) {
        state.value = DevicePowerState(isPowerSaveMode = isPowerSaveMode, thermalSeverity = thermalSeverity)
    }
}

@Singleton
internal class LocalFakeServiceBridge @Inject constructor() : RecordingServiceBridge {
    var ensureStartedCount: Int = 0
        private set
    var stopServiceCount: Int = 0
        private set
    var nextEnsureStartedError: Throwable? = null
    var onEnsureStarted: (suspend () -> Unit)? = null

    /** Whether the one service both engines share runs, as Android would have it. */
    var isRunning: Boolean = false
        private set

    override suspend fun ensureStarted() {
        ensureStartedCount += 1
        onEnsureStarted?.invoke()
        nextEnsureStartedError?.let { error ->
            nextEnsureStartedError = null
            throw error
        }
        isRunning = true
    }

    override fun stopService() {
        stopServiceCount += 1
        isRunning = false
    }
}

@Singleton
internal class LocalFakeNotificationPoster @Inject constructor() : NotificationPoster {
    /** Every notification posted, oldest first. */
    val posted: MutableList<Notification> = Collections.synchronizedList(mutableListOf())

    /** The one in the shade now. */
    @Volatile
    var showing: Notification? = null
        private set

    override fun canPostPromotedNotifications(): Boolean = true
    override fun post(notificationId: Int, notification: Notification) {
        posted += notification
        showing = notification
    }
    override fun cancel(notificationId: Int) {
        showing = null
    }
}

internal class LocalFakeHikeReminderNotifier(var isAuthorized: Boolean = true) : HikeReminderNotifier {
    data class PostedRecord(val reminder: HikeReminder, val distanceUnit: DistanceUnit, val timeZoneId: String?)

    private val lock = Any()
    var canPostGate: CompletableDeferred<Unit>? = null
    var postGate: CompletableDeferred<Unit>? = null
    var canPostChecks: Int = 0
        private set
    var refuseNextPosts: Int = 0
    var refusedPosts: Int = 0
        private set
    private val postedList = ArrayList<PostedRecord>()
    private val withdrawnList = ArrayList<HikeReminderKind>()

    val posted: List<PostedRecord>
        get() = synchronized(lock) { postedList.toList() }

    val postedReminders: List<HikeReminder>
        get() = synchronized(lock) { postedList.map { it.reminder } }

    val postedKinds: List<HikeReminderKind>
        get() = synchronized(lock) { postedList.map { it.reminder.kind } }

    val withdrawn: List<HikeReminderKind>
        get() = synchronized(lock) { withdrawnList.toList() }

    override suspend fun canPost(): Boolean {
        synchronized(lock) { canPostChecks += 1 }
        canPostGate?.await()
        return isAuthorized
    }

    override suspend fun post(reminder: HikeReminder, distanceUnit: DistanceUnit, timeZoneId: String?): Boolean {
        postGate?.await()
        return synchronized(lock) {
            when {
                !isAuthorized -> false
                refuseNextPosts > 0 -> {
                    refuseNextPosts -= 1
                    refusedPosts += 1
                    false
                }
                else -> {
                    postedList.add(PostedRecord(reminder, distanceUnit, timeZoneId))
                    true
                }
            }
        }
    }

    override fun withdraw(kind: HikeReminderKind) {
        synchronized(lock) { withdrawnList.add(kind) }
    }
}

/** The one wake-up that waits, as Android keeps it. */
internal class LocalFakeAutoPauseReminderAlarm : AutoPauseReminderAlarm {
    @Volatile
    var waitsForElapsedMillis: Long? = null
        private set

    override fun schedule(atElapsedMillis: Long) {
        waitsForElapsedMillis = atElapsedMillis
    }

    override fun cancel() {
        waitsForElapsedMillis = null
    }
}

/** Whatever ended the app's last process, it was not the hiker, unless a test says so. */
internal class LocalFakeEndedProcesses(var hikerStoppedTheApp: Boolean = false) : EndedProcesses {
    override fun didHikerStopTheApp(): Boolean = hikerStoppedTheApp
}

internal class LocalFakeWeatherRepository : WeatherRepository {
    val badgeFlow = MutableStateFlow<WeatherBadgeState>(WeatherBadgeState.Idle)
    var walkDaylightProvider: (HikeId, GeoCoordinate?) -> WalkDaylight? = { _, _ -> null }

    override val badgeState: StateFlow<WeatherBadgeState> = badgeFlow.asStateFlow()
    val placedFlow = MutableStateFlow(app.openhikes.core.model.PlacedWeatherBadge())
    override val placedBadge: StateFlow<app.openhikes.core.model.PlacedWeatherBadge> = placedFlow.asStateFlow()

    /** Whether the badge is pinned to the hiker, as a recording pins it. */
    var isPinned = false
        private set
    val pins = mutableListOf<GeoCoordinate?>()
    val moves = mutableListOf<GeoCoordinate>()
    val sessions = mutableListOf<WeatherAlertSession>()

    /** Whether anything at all was asked of the weather, which would load it and may request it. */
    val isUntouched: Boolean
        get() = startCalls == 0 && pins.isEmpty() && moves.isEmpty() && sessions.isEmpty()
    private var startCalls = 0

    override fun start() {
        startCalls += 1
    }

    override fun pinToHiker(coordinate: GeoCoordinate?) {
        isPinned = true
        pins += coordinate
    }

    override fun unpinFromHiker() {
        isPinned = false
    }

    override fun focusOnTrail(hikeId: HikeId, name: String, coordinates: List<GeoCoordinate>) = Unit
    override fun focusOnPlace(coordinate: GeoCoordinate, name: String) = Unit
    override fun defaultToHiker(coordinate: GeoCoordinate) {
        moves += coordinate
    }

    override fun hikerMoved(coordinate: GeoCoordinate) {
        moves += coordinate
    }

    override fun focusOnHiker(coordinate: GeoCoordinate) = Unit
    override fun updateAlertSession(session: WeatherAlertSession) {
        sessions += session
    }

    /** What the real repository asks before each request and each warning. */
    var check: app.openhikes.core.data.HikeWeatherCheck? = null
        private set
    var resumeCalls = 0
        private set

    override fun checkWith(hike: app.openhikes.core.data.HikeWeatherCheck) {
        check = hike
    }

    override fun resumeRequests() {
        resumeCalls += 1
    }

    override fun refreshNow() = Unit
    override suspend fun openWarning(warning: OpenedWeatherWarning): OpenedWeatherWarning? = null
    override suspend fun resolvePlaceForCurrentSubject() = Unit
    override fun daylightForWalk(hikeId: HikeId, coordinate: GeoCoordinate?): WalkDaylight? =
        walkDaylightProvider(hikeId, coordinate)
}

internal class LocalGatedUserSettingsRepository(override val userSettings: Flow<UserSettings>) :
    UserSettingsRepository by LocalFakeUserSettingsRepository()

internal class LocalFakeUserSettingsRepository(initial: UserSettings = UserSettings()) : UserSettingsRepository {
    private val state = MutableStateFlow(initial)
    override val userSettings: Flow<UserSettings> = state.asStateFlow()
    override suspend fun setShowsHikingRoutes(enabled: Boolean) = Unit
    override suspend fun setAutoPauseEnabled(enabled: Boolean) {
        state.update { it.copy(autoPauseEnabled = enabled) }
    }

    override suspend fun setHikeRemindersEnabled(enabled: Boolean) {
        state.update { it.copy(hikeRemindersEnabled = enabled) }
    }

    override suspend fun setLiveUpdatesEnabled(enabled: Boolean) = Unit
    override suspend fun setKeepScreenAwake(enabled: Boolean) = Unit
    override suspend fun setAutoSaveTilesEnabled(enabled: Boolean) = Unit
    override suspend fun setSavePhotosToLibrary(enabled: Boolean) = Unit
    override suspend fun setSavesHikesToHealthConnect(enabled: Boolean) = Unit
    override suspend fun setBackgroundTrailTrackingEnabled(enabled: Boolean) {
        state.update { it.copy(backgroundTrailTrackingEnabled = enabled) }
    }

    override suspend fun setCommonsPhotosEnabled(enabled: Boolean) = Unit
    override suspend fun setMapStyleId(styleId: String) = Unit
    override suspend fun useOpenHikesMap() = Unit
    override suspend fun setOfflineCountriesExtraDetail(enabled: Boolean) = Unit
    override suspend fun setOfflineCountriesElevationData(enabled: Boolean) = Unit

    /** Thrown, once, by the next junction warnings write instead of storing it. */
    var nextJunctionWarningsWriteFailure: Exception? = null

    /** Awaited, once, by the next junction warnings write after storing it: the store has it, its caller not yet. */
    var nextJunctionWarningsReply: CompletableDeferred<Unit>? = null

    override suspend fun setJunctionWarningsEnabled(enabled: Boolean) {
        nextJunctionWarningsWriteFailure?.let { failure ->
            nextJunctionWarningsWriteFailure = null
            throw failure
        }
        state.update { it.copy(junctionWarningsEnabled = enabled) }
        nextJunctionWarningsReply?.let { reply ->
            nextJunctionWarningsReply = null
            reply.await()
        }
    }

    override suspend fun setShowsPlacePins(enabled: Boolean) {
        state.update { it.copy(showsPlacePins = enabled) }
    }

    override suspend fun setTrailPhotosShown(shown: Boolean) {
        state.update { it.copy(trailPhotosShown = shown) }
    }

    override suspend fun setMotionAccessAsked(asked: Boolean) {
        state.update { it.copy(motionAccessAsked = asked) }
    }

    override suspend fun setMotionDisclosureAccepted(version: Int) {
        state.update { it.copy(motionDisclosureAcceptedVersion = version) }
    }

    override suspend fun setNotificationsDeclined(declined: Boolean) {
        state.update { it.copy(notificationsDeclined = declined) }
    }

    override suspend fun setPlaceSymbolVisible(symbol: app.openhikes.core.model.TrailPlaceSymbol, visible: Boolean) {
        state.update { current ->
            val next = if (visible) current.hiddenPlaceSymbols - symbol else current.hiddenPlaceSymbols + symbol
            current.copy(hiddenPlaceSymbols = next)
        }
    }

    override suspend fun setHikeListSort(sort: app.openhikes.core.model.HikeListSort) {
        state.update { it.copy(hikeListSort = sort) }
    }

    override suspend fun setRouteColoring(coloring: app.openhikes.core.model.RouteColoring) {
        state.update { it.copy(routeColoring = coloring) }
    }

    override suspend fun setWalkShareLayout(layout: app.openhikes.core.model.WalkShareLayout) {
        state.update { it.copy(walkShareLayout = layout) }
    }
}

@Suppress("TooManyFunctions")
internal class LocalFakeHikeRepository : HikeRepository {
    private val hikesState = MutableStateFlow<List<Hike>>(emptyList())
    private val localStateMap = MutableStateFlow<Map<HikeId, HikeLocalState>>(emptyMap())
    var nextFinalizeFailure: Throwable? = null
    var nextDeleteRecordingDraftFailure: Throwable? = null
    var createDraftGate: CompletableDeferred<Unit>? = null

    /** Number of upcoming draft claims that fail as a full phone's database write would. */
    var failingDraftClaims: Int = 0
    var finalizeGate: CompletableDeferred<Unit>? = null
    var lastFinalizedPrepared: PreparedRecording? = null
    var lastFinalizedEndedAtEpochMillis: Long? = null
    var finalizeCount: Int = 0
        private set

    /** Number of upcoming [observeHike] reads that fail as an unreadable database would. */
    var failingHikeLookups: Int = 0

    /** Holds [observeHike] reads until completed, as a slow database would. */
    var hikeLookupGate: CompletableDeferred<Unit>? = null

    override val hikes: Flow<List<HikeSummary>> = hikesState.map { list ->
        list.filterNot { it.isRecording }.map { it.toSummary() }
    }
    override val libraryLines: Flow<List<app.openhikes.core.model.LibraryLine>> = MutableStateFlow(emptyList())
    override val totalsInvalidation: Flow<Long> = MutableStateFlow(0L)

    override val libraryOutingsInvalidation: Flow<Long> = MutableStateFlow(0L)

    override val trailVersions: Flow<Map<HikeId, app.openhikes.core.model.TrailVersion>> = MutableStateFlow(emptyMap())

    fun setLocalStateForTest(localState: HikeLocalState) {
        localStateMap.update { it + (localState.hikeId to localState) }
    }

    override fun observeHike(hikeId: HikeId): Flow<Hike?> = flow {
        hikeLookupGate?.await()
        if (failingHikeLookups > 0) {
            failingHikeLookups--
            throw IOException("Hike lookup failed")
        }
        emitAll(hikesState.map { list -> list.firstOrNull { it.id == hikeId } })
    }
    override fun observeDisplayTitle(hikeId: HikeId): Flow<String?> =
        hikesState.map { list -> list.firstOrNull { it.id == hikeId }?.displayTitle }
    override fun observeMapRoute(hikeId: HikeId): Flow<HikeMapRoute?> = flowOf(null)
    override fun observeLocalState(hikeId: HikeId): Flow<HikeLocalState?> = localStateMap.map { it[hikeId] }
    override fun observeWalks(hikeId: HikeId): Flow<List<app.openhikes.core.model.HikeWalk>> =
        MutableStateFlow(emptyList())
    override fun observeWalkWithHike(hikeId: HikeId, walkId: String) = error("Unused")

    override fun observeWalk(walkId: String): Flow<app.openhikes.core.model.HikeWalk?> = MutableStateFlow(null)
    override suspend fun importGpxBytes(
        bytes: ByteArray,
        fileName: String?,
        chooser: GpxTrackChooser
    ): GpxImportResult = error("Unused")
    override suspend fun importGpxUri(uriString: String, chooser: GpxTrackChooser): GpxImportResult = error("Unused")
    override suspend fun renameHike(hikeId: HikeId, draftTitle: String): Result<Unit> = error("Unused")
    override suspend fun updateRouteStyle(hikeId: HikeId, style: RouteStyleUpdate): Result<Unit> = error("Unused")
    override suspend fun saveTrailBreakdowns(
        hikeId: HikeId,
        expectedRouteRevision: String,
        breakdowns: app.openhikes.core.model.HikeTrailBreakdowns
    ): Result<Boolean> = Result.success(true)
    override suspend fun fillHikeElevation(
        hikeId: HikeId,
        samples: app.openhikes.core.model.RouteHeightSamples
    ): Result<Boolean> = Result.success(false)
    override suspend fun setAutoFollowEnabled(
        hikeId: HikeId,
        enabled: Boolean,
        expectedGeneration: Long?
    ): Result<Unit> = Result.success(Unit)
    override suspend fun saveWalkInProgress(
        hikeId: HikeId,
        record: app.openhikes.core.model.TrailWalkRecord?,
        mayCommit: (() -> Boolean)?
    ): Result<Unit> = runCatching { check(record == null || mayCommit?.invoke() != false) }
    override suspend fun getOpenWalksInProgress(): Result<List<app.openhikes.core.model.TrailWalkRecord>> =
        Result.success(emptyList())
    override suspend fun finishWalk(
        record: app.openhikes.core.model.TrailWalkRecord,
        endedAtEpochMillis: Long,
        reason: app.openhikes.core.model.TrailWalkEndReason,
        expectedGeneration: Long?
    ): Result<app.openhikes.core.model.HikeWalk?> = Result.success(null)
    override suspend fun deleteHike(hikeId: HikeId): Result<Unit> = error("Unused")
    override suspend fun saveSharedHike(
        hike: app.openhikes.core.model.SharedHike,
        hikeId: HikeId,
        dateEpochMillis: Long
    ): Result<Hike?> = error("Unused")
    override suspend fun hasStoredWatchWalk(hikeId: HikeId): Boolean = error("Unused")
    override suspend fun saveWatchWalk(
        hikeId: HikeId,
        title: String,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording
    ): Result<Hike?> = error("Unused")
    override suspend fun saveDrawnTrail(
        title: String,
        distanceMeters: Double,
        route: List<app.openhikes.core.model.RouteCoordinate>,
        madeOnEpochMillis: Long,
        places: List<app.openhikes.core.model.TrailPoint>,
        commonsPhotos: List<app.openhikes.core.model.CommonsTrailPhoto>,
        hikeId: HikeId
    ): Result<Hike> = error("Unused")
    override suspend fun importCommunityTrail(
        listing: app.openhikes.core.model.CommunityListing,
        route: List<app.openhikes.core.model.RouteCoordinate>,
        commonsPhotos: List<app.openhikes.core.model.CommonsTrailPhoto>
    ): Result<app.openhikes.core.model.CommunityImportOutcome> = error("Unused")
    override fun observeMissingCommunityPhotoCount(hikeId: HikeId): Flow<Int> = error("Unused")
    override suspend fun retryCommunityPhotoImport(
        hikeId: HikeId,
        stagedPhotos: List<app.openhikes.core.model.CommonsTrailPhoto>
    ): Result<app.openhikes.core.model.CommunityPhotoCopyResult> = error("Unused")
    override suspend fun loadRouteEditSources(hikeId: HikeId) = error("Unused")
    override suspend fun applyRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<app.openhikes.core.model.RouteCoordinate>,
        edited: app.openhikes.core.model.EditedLine
    ) = error("Unused")
    override suspend fun revertRouteEdit(
        hikeId: HikeId,
        expectedCurrentRoute: List<app.openhikes.core.model.RouteCoordinate>
    ) = error("Unused")
    override suspend fun markRouteChecksLooked(
        hikeId: HikeId,
        expectedCurrentRoute: List<app.openhikes.core.model.RouteCoordinate>,
        expectedEdit: app.openhikes.core.model.RouteEdit
    ) = error("Unused")
    override suspend fun addPlace(hikeId: HikeId, place: app.openhikes.core.model.TrailPoint) = Result.success(true)
    override suspend fun editPlace(
        hikeId: HikeId,
        placeId: String,
        name: String,
        symbol: app.openhikes.core.model.TrailPlaceSymbol?,
        note: String,
        coordinate: app.openhikes.core.model.GeoCoordinate?
    ) = Result.success(true)
    override suspend fun removePlace(hikeId: HikeId, placeId: String) = Result.success(Unit)
    override suspend fun addCameraPhoto(
        hikeId: HikeId,
        rawBytes: ByteArray,
        capturedAtEpochMillis: Long?,
        coordinate: app.openhikes.core.model.GeoCoordinate?,
        placeId: String?,
        saveToSystemLibrary: Boolean,
        photoId: String
    ): Result<app.openhikes.core.model.HikePhoto> {
        val photo = app.openhikes.core.model.HikePhoto(
            id = photoId,
            hikeId = hikeId,
            capturedAtEpochMillis = capturedAtEpochMillis ?: 0L,
            coordinate = coordinate,
            placeId = placeId
        )
        hikesState.update { list ->
            list.map { h -> if (h.id == hikeId) h.copy(photos = h.photos + photo) else h }
        }
        return Result.success(photo)
    }
    override suspend fun addPickedPhoto(
        hikeId: HikeId,
        bytes: ByteArray,
        assetLocalIdentifier: String?,
        fallbackCoordinate: app.openhikes.core.model.GeoCoordinate?,
        placeId: String?,
        photoId: String
    ) = error("Unused")
    override suspend fun addPickedPhotoUri(
        hikeId: HikeId,
        uriString: String,
        fallbackCoordinate: app.openhikes.core.model.GeoCoordinate?,
        placeId: String?
    ) = error("Unused")
    override suspend fun addDiscoveredPhoto(
        hikeId: HikeId,
        bytes: ByteArray,
        match: app.openhikes.core.model.LibraryPhotoMatch,
        expectedPlanFingerprint: Long
    ) = error("Unused")
    override suspend fun removePhoto(hikeId: HikeId, photoId: String) = Result.success(Unit)
    override suspend fun readPhotoBytes(photo: app.openhikes.core.model.HikePhoto): ByteArray? = null
    override suspend fun readPhotoThumbnailBytes(photo: app.openhikes.core.model.HikePhoto): ByteArray? = null
    override suspend fun hasPhotoFile(photo: app.openhikes.core.model.HikePhoto): Boolean = false
    override suspend fun prepareSharePhotoFile(
        hikeTitle: String,
        positionOneBased: Int,
        photo: app.openhikes.core.model.HikePhoto
    ) = error("Unused")
    override suspend fun exportHikeArchiveToUri(
        hikeId: HikeId,
        uriString: String,
        allowedMissingPhotoIds: Set<String>,
        requiredPhotoIds: Set<String>
    ) = error("Unused")
    override suspend fun prepareShareFile(
        hikeId: HikeId,
        format: app.openhikes.core.model.HikeExportFormat,
        allowedMissingPhotoIds: Set<String>
    ) = error("Unused")
    override suspend fun measurePhotoStorageBytes(): Long = 0L
    override suspend fun reclaimOrphanedPhotos(): Result<Int> = Result.success(0)
    override suspend fun saveCustomHikeOrder(orderedIds: List<HikeId>): Result<Unit> = Result.success(Unit)
    override suspend fun clearCustomHikeOrder(): Result<Unit> = Result.success(Unit)
    override suspend fun validateElevationMetrics(hikeIds: List<HikeId>): Result<Boolean> = Result.success(false)
    override suspend fun computeLibraryTotals(
        asOfEpochMillis: Long,
        zoneId: java.time.ZoneId
    ): Result<app.openhikes.core.model.LibraryTotals> = error("Unused")

    override suspend fun computeLibraryHistory(
        asOfEpochMillis: Long,
        zoneId: java.time.ZoneId
    ): Result<app.openhikes.core.model.LibraryHistory> = error("Unused")
    override suspend fun seedFixtureIfConfigured(): HikeId? = null

    fun getHike(hikeId: HikeId): Hike? = hikesState.value.firstOrNull { it.id == hikeId }

    /** The recording drafts there are, which [hikes] leaves out. */
    val drafts: List<Hike>
        get() = hikesState.value.filter { it.isRecording }

    /** Changes a saved hike as the hiker's rename or deletion would, between two launches. */
    fun replaceHikeForTest(hikeId: HikeId, transform: (Hike) -> Hike?) {
        hikesState.update { hikes -> hikes.mapNotNull { if (it.id == hikeId) transform(it) else it } }
    }

    override suspend fun createOrClaimRecordingDraft(
        hikeId: HikeId,
        startedAtEpochMillis: Long,
        title: String
    ): Result<Hike> {
        createDraftGate?.await()
        val failsThisClaim = failingDraftClaims > 0
        if (failsThisClaim) failingDraftClaims -= 1
        // As the library does: a hike already there is answered as it is, and only a draft is claimed.
        val existing = getHike(hikeId)
        if (existing?.isRecording == true && !failsThisClaim) {
            localStateMap.update { it + (hikeId to HikeLocalState(hikeId = hikeId, ownsRecordingDraft = true)) }
        }
        return when {
            failsThisClaim -> Result.failure(java.io.IOException("database or disk is full"))
            existing != null -> Result.success(existing)
            else -> createDraft(hikeId, startedAtEpochMillis, title)
        }
    }

    private fun createDraft(hikeId: HikeId, startedAtEpochMillis: Long, title: String): Result<Hike> {
        val draft = Hike(
            id = hikeId,
            title = HikeTitle.bounded(title).orEmpty().ifBlank { "Hike" },
            distanceMeters = 0.0,
            dateEpochMillis = startedAtEpochMillis,
            tintHex = RouteTint.DEFAULT_HEX,
            isRecording = true
        )
        hikesState.update { it.filterNot { h -> h.id == hikeId } + draft }
        localStateMap.update { it + (hikeId to HikeLocalState(hikeId = hikeId, ownsRecordingDraft = true)) }
        return Result.success(draft)
    }

    override suspend fun finalizeRecordingDraft(
        hikeId: HikeId,
        title: String,
        customName: String?,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long,
        prepared: PreparedRecording
    ): Result<FinalizedRecording> {
        finalizeGate?.await()
        var lastPrepared: PreparedRecording? = null
        val failure = nextFinalizeFailure?.also { nextFinalizeFailure = null }
        // As the library does: a hike saved already is answered as it is, never saved over.
        getHike(hikeId)?.takeIf { failure == null && !it.isRecording }?.let { saved ->
            return Result.success(FinalizedRecording(saved, hikeGeneration(hikeId)))
        }
        val initialEdit = app.openhikes.core.model.RouteEdit(
            assembly = prepared.assembly,
            notOnFoot = prepared.notOnFoot
        ).takeUnless { it.isEmpty }
        val existing = getHike(hikeId)
        val finalized = Hike(
            id = hikeId,
            title = title,
            customName = customName,
            distanceMeters = prepared.distanceMeters,
            durationSeconds = prepared.recordedSeconds,
            dateEpochMillis = startedAtEpochMillis,
            tintHex = RouteTint.DEFAULT_HEX,
            routeWidthDp = HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
            linePattern = RouteLinePattern.Default,
            routeBorderHex = RouteBorder.NONE_HEX,
            route = prepared.route,
            routeEdit = initialEdit,
            places = existing?.places.orEmpty(),
            photos = existing?.photos.orEmpty()
        )
        return if (failure != null) {
            Result.failure(failure)
        } else {
            lastPrepared = prepared
            lastFinalizedPrepared = lastPrepared
            lastFinalizedEndedAtEpochMillis = endedAtEpochMillis
            finalizeCount += 1
            hikesState.update { it.filterNot { h -> h.id == hikeId } + finalized }
            localStateMap.update { it + (hikeId to HikeLocalState(hikeId = hikeId, ownsRecordingDraft = false)) }
            Result.success(FinalizedRecording(finalized, hikeGeneration(hikeId)))
        }
    }

    override suspend fun deleteRecordingDraft(hikeId: HikeId): Result<Unit> {
        nextDeleteRecordingDraftFailure?.let { failure ->
            nextDeleteRecordingDraftFailure = null
            return Result.failure(failure)
        }
        hikesState.update { it.filterNot { h -> h.id == hikeId && h.isRecording } }
        return Result.success(Unit)
    }

    override suspend fun deleteOwnedOrphanedRecordingDrafts(exceptHikeId: HikeId?): Result<Int> {
        val owned = localStateMap.value.filterValues { it.ownsRecordingDraft }.keys
        val removed = hikesState.value.filter { it.isRecording && it.id != exceptHikeId && owned.contains(it.id) }
            .map { it.id }.toSet()
        hikesState.update { it.filterNot { h -> removed.contains(h.id) } }
        return Result.success(removed.size)
    }
}

@Singleton
@Suppress("TooManyFunctions")
internal class LocalFakeRecordingController @Inject constructor() : RecordingController {
    private val stateFlow = MutableStateFlow(RecordingSessionState())
    override val state: StateFlow<RecordingSessionState> = stateFlow.asStateFlow()
    override val stats: StateFlow<RecordingStatsSnapshot> = MutableStateFlow(RecordingStatsSnapshot())
    override val trace: StateFlow<RecordingTraceSnapshot> = MutableStateFlow(RecordingTraceSnapshot())
    override val completedSave = MutableStateFlow<CompletedRecordingSave?>(null)

    var pauseCount: Int = 0
        private set
    var resumeCount: Int = 0
        private set
    var letGoOfUnclaimedWalkCount: Int = 0
        private set

    /** Android refuses each resume the location service, while set. */
    var refusesResume: Boolean = false

    fun publish(state: RecordingSessionState) {
        stateFlow.value = state
    }

    override fun letGoOfUnclaimedWalk() {
        letGoOfUnclaimedWalkCount += 1
    }

    /** What [elapsedSeconds] reports: the session clock a test sets. */
    var elapsed: Double = 0.0

    override fun elapsedSeconds(): Double = elapsed
    override fun photoCoordinateAt(shutterEpochMillis: Long?): app.openhikes.core.model.GeoCoordinate? = null
    override fun consumeCompletedSave(hikeId: HikeId) = Unit
    override suspend fun start() {
        stateFlow.value = RecordingSessionState(
            phase = RecordingPhase.WAITING_FOR_FIX,
            sessionId = "service-test-1",
            sessionStartedAtEpochMillis = 1_781_510_400_000L,
            draftTitle = RecordingTitle.defaultTitle(1_781_510_400_000L, EnglishRecordingTitleWords)
        )
    }

    override suspend fun onPermissionResult(grantedFine: Boolean) = Unit
    override suspend fun pause(expectedSessionId: String?) {
        if (expectedSessionId != null && stateFlow.value.sessionId != expectedSessionId) return
        pauseCount += 1
        stateFlow.value = stateFlow.value.copy(phase = RecordingPhase.PAUSED)
    }

    override suspend fun resume(expectedSessionId: String?): RecordingFailure? {
        if (expectedSessionId != null && stateFlow.value.sessionId != expectedSessionId) return null
        resumeCount += 1
        stateFlow.value = if (refusesResume) {
            stateFlow.value.copy(failure = RecordingFailure.ResumeRefused)
        } else {
            stateFlow.value.copy(phase = RecordingPhase.RECORDING, failure = null)
        }
        return stateFlow.value.failure
    }

    override suspend fun settledStopDecision(expectedSessionId: String?): SettledRecordingStop? = null
    override suspend fun suggestedTitleForSession(expectedSessionId: String): String? =
        "Test Hike".takeIf { stateFlow.value.sessionId == expectedSessionId }
    override suspend fun stop(customName: String?, offeredTitle: String?, expectedSessionId: String?): Result<Hike> =
        error("Unused")
    override suspend fun retrySave(): Result<Hike> = error("Unused")
    override suspend fun discard() {
        stateFlow.value = RecordingSessionState()
    }

    override suspend fun discardSession(expectedSessionId: String): Boolean =
        if (stateFlow.value.sessionId != expectedSessionId) {
            false
        } else {
            discard()
            true
        }

    override suspend fun discardSessionIfEmpty(
        expectedSessionId: String
    ): app.openhikes.core.model.EmptySessionDiscardResult = if (discardSession(expectedSessionId)) {
        app.openhikes.core.model.EmptySessionDiscardResult.Discarded
    } else {
        app.openhikes.core.model.EmptySessionDiscardResult.StaleOrBusy
    }

    override fun dismissFailure() = Unit
    override fun dismissRecoveryNotice() = Unit
    override suspend fun recoverOpenSession(automaticallyResume: Boolean) = Unit
    override suspend fun flushJournal() = Unit
}

internal data class FakeSpokenCall(
    val text: String,
    val queueMode: Int,
    val utteranceId: String,
    val voice: JunctionSpeechVoice?,
    val language: java.util.Locale?
)

internal class FakeJunctionSpeechBackend(
    var voices: Set<JunctionSpeechVoice> = emptySet(),
    val languageAvailability: MutableMap<String, Int> = LinkedHashMap(),
    var nextSetLanguageResult: Int? = null,
    var nextSetVoiceResult: Int = android.speech.tts.TextToSpeech.SUCCESS,
    private val onInit: (JunctionSpeechBackend, Int) -> Unit
) : JunctionSpeechBackend {
    var listener: JunctionUtteranceListener? = null
        private set
    var selectedVoice: JunctionSpeechVoice? = null
        private set
    var selectedLanguage: java.util.Locale? = null
        private set
    var audioAttributes: android.media.AudioAttributes? = null
        private set
    var stopCount: Int = 0
        private set
    var shutdownCount: Int = 0
        private set
    var throwOnNextSpeak: Boolean = false
    val queuedSpeakResults: ArrayDeque<Int> = ArrayDeque()
    val spokenCalls: MutableList<FakeSpokenCall> = ArrayList()

    fun completeInit(status: Int = android.speech.tts.TextToSpeech.SUCCESS) {
        onInit(this, status)
    }

    fun triggerUtteranceStart(utteranceId: String) {
        listener?.onStart(utteranceId)
    }

    fun triggerUtteranceDone(utteranceId: String) {
        listener?.onDone(utteranceId)
    }

    fun triggerUtteranceError(utteranceId: String) {
        listener?.onError(utteranceId)
    }

    override fun availableVoices(): Set<JunctionSpeechVoice> = voices

    override fun isLanguageAvailable(locale: java.util.Locale): Int {
        val exact = languageAvailability[locale.toLanguageTag()] ?: languageAvailability[locale.language]
        val match = voices.firstOrNull {
            it.isInstalled && it.locale.language.equals(locale.language, ignoreCase = true)
        }
        return exact ?: if (match != null) {
            android.speech.tts.TextToSpeech.LANG_AVAILABLE
        } else {
            android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    override fun setVoice(voice: JunctionSpeechVoice): Int {
        selectedVoice = voice
        return nextSetVoiceResult
    }

    override fun setLanguage(locale: java.util.Locale): Int {
        selectedLanguage = locale
        return nextSetLanguageResult ?: isLanguageAvailable(locale)
    }

    override fun setAudioAttributes(attributes: android.media.AudioAttributes): Int {
        audioAttributes = attributes
        return android.speech.tts.TextToSpeech.SUCCESS
    }

    override fun setUtteranceListener(listener: JunctionUtteranceListener?) {
        this.listener = listener
    }

    override fun speak(text: String, queueMode: Int, utteranceId: String): Int {
        if (throwOnNextSpeak) {
            throwOnNextSpeak = false
            error("TTS speak threw")
        }
        val result = if (queuedSpeakResults.isEmpty()) {
            android.speech.tts.TextToSpeech.SUCCESS
        } else {
            queuedSpeakResults.removeFirst()
        }
        if (result == android.speech.tts.TextToSpeech.SUCCESS) {
            spokenCalls.add(
                FakeSpokenCall(
                    text = text,
                    queueMode = queueMode,
                    utteranceId = utteranceId,
                    voice = selectedVoice,
                    language = selectedLanguage
                )
            )
        }
        return result
    }

    override fun stop(): Int {
        stopCount += 1
        return android.speech.tts.TextToSpeech.SUCCESS
    }

    override fun shutdown() {
        shutdownCount += 1
    }
}

internal class FakeJunctionSpeechBackendFactory(
    var voicesProvider: (attemptIndex: Int) -> Set<JunctionSpeechVoice> = { emptySet() },
    var autoInitStatuses: ArrayDeque<Int?> = ArrayDeque()
) : JunctionSpeechBackendFactory {
    val createdBackends: MutableList<FakeJunctionSpeechBackend> = ArrayList()
    var throwOnNextCreate: Boolean = false

    val allSpokenCalls: List<FakeSpokenCall>
        get() = createdBackends.flatMap { it.spokenCalls }

    override fun create(
        context: android.content.Context,
        onInit: (backend: JunctionSpeechBackend, status: Int) -> Unit
    ): JunctionSpeechBackend {
        if (throwOnNextCreate) {
            throwOnNextCreate = false
            error("TTS engine creation threw")
        }
        val attempt = createdBackends.size
        val created = FakeJunctionSpeechBackend(
            voices = voicesProvider(attempt),
            onInit = onInit
        )
        createdBackends.add(created)
        val autoStatus = if (autoInitStatuses.isEmpty()) null else autoInitStatuses.removeFirst()
        if (autoStatus != null) {
            created.completeInit(autoStatus)
        }
        return created
    }
}

/** The gate as a hiker who never turned *Background Trail Tracking* on has it: it holds nothing back. */
internal fun nothingKeptOnPhone(clock: OpenHikesClock, scope: CoroutineScope): LocationsKeptOnPhone =
    LocationsKeptOnPhone(LocalFakeUserSettingsRepository(), clock, scope)
