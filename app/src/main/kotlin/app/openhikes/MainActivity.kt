package app.openhikes

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DEFAULT_ARGS_KEY
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.DarkModeAtLaunch
import app.openhikes.core.data.DriveSync
import app.openhikes.core.data.HikeHealthExport
import app.openhikes.core.data.HikeLinkRepository
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.BackgroundTrailTracking
import app.openhikes.core.location.HikeReminderActionHandler
import app.openhikes.core.location.HikeReminderController
import app.openhikes.core.location.HikeReminderLanding
import app.openhikes.core.location.HikeWeatherSync
import app.openhikes.core.location.InterruptedHikeNotice
import app.openhikes.core.location.LocationsKeptOnPhone
import app.openhikes.core.location.QuickSettingsRecordingCoordinator
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingForegroundService
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.RecordingStartHandoff
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.network.VectorTileArchivesManager
import app.openhikes.core.ui.navigation.EntryProviderInstaller
import app.openhikes.feature.community.CommunitySaveFailureHost
import app.openhikes.feature.community.CommunityTrailSaver
import app.openhikes.feature.hikes.IncomingGpxImportHost
import app.openhikes.feature.hikes.IncomingGpxImportViewModel
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.quicksettings.PendingQuickSettingsCommand
import app.openhikes.quicksettings.QuickSettingsCommand
import app.openhikes.quicksettings.QuickSettingsCommandRelay
import app.openhikes.review.ScreenInFront
import app.openhikes.shell.HikeNotificationsHost
import app.openhikes.shell.HikeNotificationsViewModel
import app.openhikes.shell.MapShellViewModel
import app.openhikes.shell.OpenHikeRequests
import app.openhikes.shell.OpenHikesApp
import app.openhikes.shell.OpenRecordingRequest
import app.openhikes.shell.RecordingTileRequests
import app.openhikes.shell.RecordingTileTarget
import app.openhikes.shortcuts.RecentHikeShortcutPublisher
import app.openhikes.weather.WeatherWarningRelay
import app.openhikes.widget.EXTRA_WIDGET_DEEP_LINK
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import kotlinx.coroutines.launch

/**
 * Single-activity entry point for OpenHikes.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var entryProviderInstallers: Set<@JvmSuppressWildcards EntryProviderInstaller>

    @Inject
    lateinit var launchConfigHolder: LaunchConfigHolder

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var recordingEntryCoordinator: RecordingEntryCoordinator

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var mapClaims: MapClaimCoordinator

    @Inject
    lateinit var hikeWeatherSync: HikeWeatherSync

    @Inject
    lateinit var locationsKeptOnPhone: LocationsKeptOnPhone

    @Inject
    lateinit var hikeReminderController: HikeReminderController

    @Inject
    lateinit var interruptedHikeNotice: InterruptedHikeNotice

    @Inject
    lateinit var vectorTileArchivesManager: VectorTileArchivesManager

    @Inject
    lateinit var quickSettingsCommandRelay: QuickSettingsCommandRelay

    @Inject
    lateinit var weatherWarningRelay: WeatherWarningRelay

    private val incomingGpxImports: IncomingGpxImportViewModel by viewModels()

    /** The one [OpenHikesApp] draws. */
    private val shellViewModel: MapShellViewModel by viewModels()

    private val hikeNotifications: HikeNotificationsViewModel by viewModels()

    @Inject
    lateinit var hikeHealthExport: HikeHealthExport

    @Inject
    lateinit var hikeLinks: HikeLinkRepository

    @Inject
    lateinit var recordingCommandCoordinator: QuickSettingsRecordingCoordinator

    @Inject
    lateinit var hikeReminderActionHandler: HikeReminderActionHandler

    @Inject
    lateinit var recentHikeShortcutPublisher: RecentHikeShortcutPublisher

    @Inject
    lateinit var mapFocusGate: MapFocusGate

    @Inject
    lateinit var communityTrailSaver: CommunityTrailSaver

    @Inject
    lateinit var backgroundTrailTracking: BackgroundTrailTracking

    @Inject
    lateinit var screenInFront: ScreenInFront

    @Inject
    lateinit var darkModeAtLaunch: DarkModeAtLaunch

    @Inject
    lateinit var driveSync: DriveSync

    private val recordingTiles = RecordingTileRequests()
    private var openRecordingRequest by mutableStateOf<OpenRecordingRequest?>(null)
    private val hikeRequests by lazy { OpenHikeRequests(trailWalkController, mapClaims) }
    private var openWalkConflictRequestCount by mutableIntStateOf(0)
    private var openTrailMakerRequestCount by mutableIntStateOf(0)
    private var openSharedHikeRequest by mutableStateOf<Pair<Int, SharedHikeLinkId>?>(null)

    /**
     * Without the extras of the launching intent. Any app can choose those, and every view model with
     * a `SavedStateHandle`, the screens' too, would take them for the state it had saved.
     */
    override val defaultViewModelCreationExtras: CreationExtras
        get() = MutableCreationExtras(super.defaultViewModelCreationExtras).apply { this[DEFAULT_ARGS_KEY] = Bundle() }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Apply debug launch Intent overrides before super.onCreate constructs Hilt ViewModels
        // and DataStore instances that depend on the effective LaunchConfig.
        EntryPointAccessors
            .fromApplication(applicationContext, LaunchConfigEntryPoint::class.java)
            .launchConfigHolder()
            .mergeWith { base -> LaunchConfigReader.merge(base, intent) }

        super.onCreate(savedInstanceState)
        // The screen Google Play's rating card stands over while this activity is in front.
        screenInFront.follow(this) { shellViewModel.isFormOpen }
        recentHikeShortcutPublisher.start()
        if (savedInstanceState == null) {
            // Nothing is restored, so whatever an earlier activity showed is no screen this one
            // moved away from, and a file this launch opens may still take the map.
            mapFocusGate.startFresh()
            darkModeAtLaunch.onAppOpened()
            handleLaunchNavigationIntent(intent)
        } else {
            darkModeAtLaunch.onScreenRestored()
            hikeRequests.restoreFrom(savedInstanceState)
            OpenRecordingRequest.restoreTile(savedInstanceState)?.let(::handleTrustedQuickSettingsCommand)
        }
        observeTrustedQuickSettingsCommands()
        weatherWarningRelay.restoreFrom(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val effectiveLaunchConfig by launchConfigHolder.current.collectAsStateWithLifecycle()
            val warningHandoff by weatherWarningRelay.pending.collectAsStateWithLifecycle()
            OpenHikesTheme {
                OpenHikesApp(
                    trailMapRenderer = trailMapRenderer,
                    entryProviderInstallers = entryProviderInstallers,
                    launchConfig = effectiveLaunchConfig,
                    openRecordingRequest = openRecordingRequest,
                    openWalkHikeRequest = hikeRequests.pending,
                    openWalkConflictRequestCount = openWalkConflictRequestCount,
                    openTrailMakerRequestCount = openTrailMakerRequestCount,
                    openSharedHikeRequest = openSharedHikeRequest,
                    openWarningRequest = warningHandoff?.request
                )
                IncomingGpxImportHost(onOpenHike = hikeRequests::request, viewModel = incomingGpxImports)
                CommunitySaveFailureHost(communityTrailSaver)
                HikeNotificationsHost(viewModel = hikeNotifications)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Android keeps the app's screen after Back or Home, so a tap on the icon is most launches.
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            darkModeAtLaunch.onAppOpened()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) driveSync.onAppForegrounded()
        }
        handleLaunchNavigationIntent(intent)
    }

    internal fun deliverNewIntent(intent: Intent) {
        onNewIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        weatherWarningRelay.saveTo(outState)
        hikeRequests.saveTo(outState)
        recordingTiles.saveTo(outState, openRecordingRequest)
    }

    override fun onRestart() {
        super.onRestart()
        // This instance kept its composition while stopped. Recheck before collection resumes.
        weatherWarningRelay.recheckPending()
    }

    override fun onStart() {
        super.onStart()
        locationsKeptOnPhone.onAppForegrounded()
        hikeRequests.onStart()
        hikeWeatherSync.onAppForegrounded()
        hikeReminderController.onAppForegrounded()
        interruptedHikeNotice.onAppForegrounded()
        hikeHealthExport.onAppForegrounded()
        hikeLinks.onAppForegrounded()
        driveSync.onAppForegrounded()
        recentHikeShortcutPublisher.onAppForegrounded()
        // Location access may have changed in Android's settings while OpenHikes was away.
        backgroundTrailTracking.refreshAccess()
        lifecycleScope.launch {
            vectorTileArchivesManager.refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        hikeRequests.onResume()
    }

    override fun onStop() {
        hikeRequests.onStop(isChangingConfigurations)
        super.onStop()
        if (!isChangingConfigurations) {
            locationsKeptOnPhone.onAppBackgrounded()
            trailWalkController.onAppBackgrounded()
            interruptedHikeNotice.onAppBackgrounded()
        }
        lifecycleScope.launch {
            recordingController.flushJournal()
        }
    }

    private fun observeTrustedQuickSettingsCommands() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { showResumedReminders() }
                quickSettingsCommandRelay.pendingCommand.collect { entry ->
                    if (entry != null) {
                        val pending = quickSettingsCommandRelay.consume(entry.sequence)
                        if (pending != null) {
                            handleTrustedQuickSettingsCommand(pending)
                        }
                    }
                }
            }
        }
    }

    private fun handleTrustedQuickSettingsCommand(pending: PendingQuickSettingsCommand) {
        if (!pending.command.needsMatchingRecording) mapFocusGate.noteChoice()
        when (pending.command) {
            QuickSettingsCommand.START_RECORDING -> handOffStart(startsRecording = true)
            QuickSettingsCommand.STOP_DISCARD_PROMPT,
            QuickSettingsCommand.OPEN_SAVE_RETRY -> {
                val target = pending.target as? LiveUpdateActionTarget.Recording ?: return
                openRecordingRequest = recordingTiles.request(
                    RecordingTileTarget(
                        command = pending.command,
                        sessionId = target.sessionId,
                        controller = recordingController,
                        entry = recordingEntryCoordinator,
                        focus = mapFocusGate,
                        disableAutomaticRecovery = launchConfigHolder.current.value.disableAutomaticRecovery
                    )
                )
            }
            QuickSettingsCommand.OPEN_RECORDING_FAILURE,
            QuickSettingsCommand.SHOW_KEPT_RECORDING -> openRecordingRequest = OpenRecordingRequest()
            QuickSettingsCommand.WALK_END_CONFLICT -> openWalkConflictRequestCount += 1
            QuickSettingsCommand.OPEN_TRAIL_MAKER -> openTrailMakerRequestCount += 1
            QuickSettingsCommand.RESUME_REMINDED -> pending.target?.let(hikeReminderActionHandler::requestResume)
        }
    }

    private fun handleLaunchNavigationIntent(targetIntent: Intent?) {
        if (targetIntent == null) return
        val opensRecording = targetIntent.getBooleanExtra(RecordingForegroundService.EXTRA_OPEN_RECORDING, false)
        val walkHikeId = targetIntent.getStringExtra(RecordingForegroundService.EXTRA_OPEN_WALK_HIKE_ID)
            ?.takeIf { it.isNotBlank() }
        val deepLinkUri = targetIntent.getStringExtra(EXTRA_WIDGET_DEEP_LINK) ?: targetIntent.dataString
        val destination = TrailWidgetDeepLink.parse(deepLinkUri)
        val sharedHikeLinkId = IncomingSharedHikeLink.linkId(targetIntent)
        // A screen asked for from outside is the hiker's newest choice even before the shell draws
        // it, so an import that ended while the app was away no longer takes the map over it.
        val asksForScreen = opensRecording || walkHikeId != null || destination != null || sharedHikeLinkId != null
        if (asksForScreen) mapFocusGate.noteChoice()
        if (opensRecording) {
            openRecordingRequest = OpenRecordingRequest()
        }
        if (walkHikeId != null) {
            val arrivalId = targetIntent.getStringExtra(RecordingForegroundService.EXTRA_ARRIVAL_ID)
            hikeRequests.request(HikeId(walkHikeId), arrivalId)
        } else {
            hikeRequests.cancelArrivalRequest()
        }
        destination?.let(::openDestination)
        // A shared hike's link only opens the screen showing it; adding it waits for the hiker's tap.
        sharedHikeLinkId?.let { linkId ->
            val nextSeq = (openSharedHikeRequest?.first ?: 0) + 1
            openSharedHikeRequest = nextSeq to linkId
        }
        importIncomingGpx(targetIntent)
    }

    /** Hands the GPX files [targetIntent] carries to the import: one file, or several shared at once. */
    private fun importIncomingGpx(targetIntent: Intent) {
        val files = IncomingGpxIntent.contentUris(targetIntent) { authority ->
            IncomingGpxIntent.isOwnAuthority(this, authority)
        }
        when (files.size) {
            0 -> Unit
            1 -> incomingGpxImports.onIncomingGpx(
                uriString = files.single().toString(),
                requireGpxFileName = IncomingGpxIntent.needsGpxFileName(targetIntent, files.single())
            )
            else -> incomingGpxImports.onIncomingGpxFiles(
                uriStrings = files.map { it.toString() },
                needingGpxFileName = files.filter { IncomingGpxIntent.needsGpxFileName(targetIntent, it) }
                    .mapTo(HashSet()) { it.toString() }
            )
        }
    }

    /** Exported links only show and ask: a Start or Stop from one waits for the hiker's own tap. */
    private fun openDestination(destination: TrailWidgetDeepLink.Destination) {
        when (destination) {
            is TrailWidgetDeepLink.Destination.Hike -> hikeRequests.request(destination.hikeId)
            TrailWidgetDeepLink.Destination.Recording -> openRecordingRequest = OpenRecordingRequest()
            TrailWidgetDeepLink.Destination.AskToStartRecording -> handOffStart(startsRecording = false)
            TrailWidgetDeepLink.Destination.AskToStopRecording -> {
                recordingEntryCoordinator.requestStopQuestion()
                openRecordingRequest = OpenRecordingRequest()
            }
        }
    }

    /**
     * Lands a Start asked for outside the recording screen where the single-authority coordinator
     * says it belongs. Only a trusted command ([startsRecording]) starts, and then in the foreground,
     * where the recording screen asks for location access; an exported link opens the screen whose
     * Start button the hiker taps.
     */
    private fun handOffStart(startsRecording: Boolean) {
        lifecycleScope.launch {
            when (recordingCommandCoordinator.foregroundStartHandoff()) {
                RecordingStartHandoff.START -> {
                    if (startsRecording) {
                        shellViewModel.startFromTrustedHandoff()
                    } else {
                        openRecordingRequest = OpenRecordingRequest()
                    }
                }
                RecordingStartHandoff.SHOW_RECORDING -> openRecordingRequest = OpenRecordingRequest()
                RecordingStartHandoff.CONFIRM_WALK_END -> openWalkConflictRequestCount += 1
            }
        }
    }

    /** Shows what became of each *Resume* tapped on a hike reminder, whether or not the outing went on. */
    private suspend fun showResumedReminders() {
        hikeReminderActionHandler.landing.collect {
            when (val landing = hikeReminderActionHandler.consumeLanding()) {
                HikeReminderLanding.Recording -> openRecordingRequest = OpenRecordingRequest()
                is HikeReminderLanding.Hike -> {
                    hikeRequests.request(landing.hikeId)
                    if (landing.isResumeRefused) shellViewModel.onReminderResumeRefused()
                }
                null -> Unit
            }
        }
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface LaunchConfigEntryPoint {
        fun launchConfigHolder(): LaunchConfigHolder
    }
}
