package app.openhikes.core.location

import android.content.Context
import android.speech.tts.TextToSpeech
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailForks
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionFinder
import app.openhikes.core.model.TrailJunctionRead
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext

/**
 * Structured cue passed to [JunctionVoice] so sentences and distances are formatted in the exact
 * resolved voice language at playback time.
 */
sealed interface JunctionSpeechPrompt {
    data object WarningsEnabled : JunctionSpeechPrompt

    data class Cue(val cue: JunctionCue, val distanceUnit: DistanceUnit) : JunctionSpeechPrompt
}

/**
 * Spoken audio seam for trail junction warnings so unit and UI tests never touch platform TTS.
 */
interface JunctionVoice {
    val speechStatus: StateFlow<JunctionSpeechStatus>

    fun prepare() = Unit

    fun speak(prompt: JunctionSpeechPrompt)

    fun dropPendingCues() = Unit

    fun stopSpeaking()

    fun release() = Unit

    fun retry() = Unit

    fun resetRetryBudget() = Unit

    fun onLocaleChanged() = Unit
}

/**
 * Source of the trail forks along a [RouteProfile], read off the walkable trail graph.
 */
interface TrailJunctionProvider {
    /**
     * Advances whenever the graph's sources change, such as an offline area installed or removed,
     * so a walk whose junctions were read on part of the graph reads them again.
     */
    val coverageRevisions: Flow<Long>
        get() = emptyFlow()

    /**
     * The junctions along [profile], keeping each of [earlier] the read could not reach again
     * (see [TrailJunctionFinder.keepingEarlier]). A walk with no graph gets none: a bend guessed
     * from the line alone is never announced as a junction.
     */
    suspend fun junctionsAlong(profile: RouteProfile, earlier: List<TrailJunction> = emptyList()): TrailJunctionRead

    /**
     * The junctions along [profile] from what the phone already holds, downloaded areas and the
     * cache, without any network request: for a walk started or brought back while OpenHikes was
     * closed, where a request would be one the hiker never opened the app for. Read as partial and
     * awaiting the network, so it is read again in full when the app next comes to the front.
     */
    suspend fun junctionsOnPhone(profile: RouteProfile, earlier: List<TrailJunction> = emptyList()): TrailJunctionRead =
        TrailJunctionRead(junctions = earlier, isPartial = true, awaitsNetwork = true, hasGraph = false)
}

@Singleton
internal class DefaultTrailJunctionProvider @Inject constructor(
    private val graphProvider: TrailGraphProvider,
    private val offlineArchives: OfflineTileArchiveSource,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : TrailJunctionProvider {
    override val coverageRevisions: Flow<Long>
        get() = offlineArchives.archiveRevision

    override suspend fun junctionsAlong(profile: RouteProfile, earlier: List<TrailJunction>): TrailJunctionRead =
        withContext(defaultDispatcher) {
            val runs = if (graphProvider.isAvailable) TrailJunctionFinder.corridorRuns(profile) else emptyList()
            if (runs.isEmpty()) {
                TrailJunctionRead(junctions = emptyList(), hasGraph = graphProvider.isAvailable)
            } else {
                // Downloaded areas answer first, then the cache, then the network within its budget.
                val assembled = graphProvider.assembledGraphForRuns(
                    runs = runs,
                    marginMeters = TrailJunctionFinder.NODE_REACH_METERS
                )
                val context = currentCoroutineContext()
                val found = assembled.graph?.let { graph ->
                    TrailJunctionFinder.junctions(profile, graph) { context.ensureActive() }
                }.orEmpty()
                val isPartial = !assembled.isComplete
                val uncovered = if (isPartial && earlier.isNotEmpty()) {
                    TrailForks.uncoveredStretches(profile, assembled.missingRegions)
                } else {
                    emptyList()
                }
                TrailJunctionRead(
                    junctions = TrailJunctionFinder.keepingEarlier(found, earlier, isPartial, uncovered),
                    isPartial = isPartial,
                    awaitsNetwork = assembled.outage != null,
                    hasGraph = assembled.graph != null
                )
            }
        }

    override suspend fun junctionsOnPhone(profile: RouteProfile, earlier: List<TrailJunction>): TrailJunctionRead =
        withContext(defaultDispatcher) {
            val runs = if (graphProvider.isAvailable) TrailJunctionFinder.corridorRuns(profile) else emptyList()
            if (runs.isEmpty()) {
                TrailJunctionRead(junctions = emptyList(), hasGraph = graphProvider.isAvailable)
            } else {
                // Downloaded areas and the cache only: `cachedGraphOnlyForRuns` never reaches the network.
                val graph = graphProvider.cachedGraphOnlyForRuns(
                    runs = runs,
                    marginMeters = TrailJunctionFinder.NODE_REACH_METERS
                )
                val context = currentCoroutineContext()
                val found = graph?.let {
                    TrailJunctionFinder.junctions(profile, it) { context.ensureActive() }
                }.orEmpty()
                // Nothing says how much of the line the phone held, so the read counts as partial and
                // is repeated in full when the app comes to the front.
                TrailJunctionRead(
                    junctions = TrailJunctionFinder.keepingEarlier(found, earlier, isPartial = true),
                    isPartial = true,
                    awaitsNetwork = true,
                    hasGraph = graph != null
                )
            }
        }
}

@Singleton
@Suppress("TooManyFunctions")
internal class AndroidJunctionVoice internal constructor(
    private val context: Context,
    private val launchConfigHolder: LaunchConfigHolder,
    private val backendFactory: JunctionSpeechBackendFactory,
    private val appLocaleProvider: AppLocaleProvider
) : JunctionVoice {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        launchConfigHolder: LaunchConfigHolder
    ) : this(
        context = context,
        launchConfigHolder = launchConfigHolder,
        backendFactory = AndroidTextToSpeechBackendFactory,
        appLocaleProvider = AndroidAppLocaleProvider(context)
    )

    private val lock = Any()
    private val statusState = MutableStateFlow(JunctionSpeechStatus.IDLE)
    override val speechStatus: StateFlow<JunctionSpeechStatus> = statusState.asStateFlow()

    private var status: JunctionSpeechStatus = JunctionSpeechStatus.IDLE
    private var generation: Long = 0L
    private var utteranceSeq: Long = 0L
    private var backend: JunctionSpeechBackend? = null
    private var initializingBackend: JunctionSpeechBackend? = null
    private var pendingPrompt: JunctionSpeechPrompt? = null
    private var activeUtteranceId: String? = null
    private var configuredLanguage: ResolvedSpeechLanguage? = null
    private var configuredSourceTags: List<String> = emptyList()
    private var consecutiveInitFailures: Int = 0
    private var consecutiveSpeakFailures: Int = 0

    private fun createUtteranceListener(owner: JunctionSpeechBackend) = object : JunctionUtteranceListener {
        override fun onStart(utteranceId: String) {
            synchronized(lock) {
                if (owner === backend && utteranceId == activeUtteranceId && status == JunctionSpeechStatus.READY) {
                    consecutiveSpeakFailures = 0
                }
            }
        }

        override fun onDone(utteranceId: String) {
            synchronized(lock) {
                if (owner === backend && utteranceId == activeUtteranceId) {
                    activeUtteranceId = null
                    consecutiveSpeakFailures = 0
                }
            }
        }

        override fun onError(utteranceId: String) {
            synchronized(lock) {
                if (owner === backend && utteranceId == activeUtteranceId && status == JunctionSpeechStatus.READY) {
                    failEngineLocked(failedEngine = owner, countAsInitFailure = false)
                }
            }
        }

        override fun onStop(utteranceId: String) {
            synchronized(lock) {
                if (owner === backend && utteranceId == activeUtteranceId) {
                    activeUtteranceId = null
                }
            }
        }
    }

    override fun prepare() {
        if (launchConfigHolder.current.value.isUiTesting) return
        synchronized(lock) {
            when (status) {
                JunctionSpeechStatus.IDLE -> if (!isRetryExhaustedLocked()) startEngineLocked()
                JunctionSpeechStatus.READY,
                JunctionSpeechStatus.UNSUPPORTED_LANGUAGE -> refreshLanguageIfChangedLocked()
                JunctionSpeechStatus.INITIALIZING,
                JunctionSpeechStatus.FAILED -> Unit
            }
        }
    }

    override fun speak(prompt: JunctionSpeechPrompt) {
        if (launchConfigHolder.current.value.isUiTesting) return
        synchronized(lock) {
            when (status) {
                JunctionSpeechStatus.IDLE -> {
                    if (!isRetryExhaustedLocked()) {
                        pendingPrompt = prompt
                        startEngineLocked()
                    }
                }
                JunctionSpeechStatus.INITIALIZING -> {
                    pendingPrompt = prompt
                }
                JunctionSpeechStatus.FAILED -> {
                    if (!isRetryExhaustedLocked()) {
                        pendingPrompt = prompt
                        startEngineLocked()
                    }
                }
                JunctionSpeechStatus.READY,
                JunctionSpeechStatus.UNSUPPORTED_LANGUAGE -> {
                    val activeEngine = backend
                    if (activeEngine == null) {
                        if (!isRetryExhaustedLocked()) {
                            pendingPrompt = prompt
                            startEngineLocked()
                        }
                    } else {
                        val resolved = ensureLanguageConfiguredLocked(activeEngine) ?: return
                        speakWithLanguageLocked(activeEngine, prompt, resolved)
                    }
                }
            }
        }
    }

    override fun dropPendingCues() {
        synchronized(lock) {
            pendingPrompt = null
        }
    }

    override fun stopSpeaking() {
        synchronized(lock) {
            pendingPrompt = null
            activeUtteranceId = null
            if (status == JunctionSpeechStatus.READY) {
                runCatching { backend?.stop() }
            }
        }
    }

    override fun release() {
        synchronized(lock) {
            generation++
            pendingPrompt = null
            activeUtteranceId = null
            configuredLanguage = null
            configuredSourceTags = emptyList()
            consecutiveInitFailures = 0
            consecutiveSpeakFailures = 0
            shutdownEngineSafely(initializingBackend)
            initializingBackend = null
            shutdownEngineSafely(backend)
            backend = null
            setStatusLocked(JunctionSpeechStatus.IDLE)
        }
    }

    override fun retry() {
        if (launchConfigHolder.current.value.isUiTesting) return
        synchronized(lock) {
            consecutiveInitFailures = 0
            consecutiveSpeakFailures = 0
            pendingPrompt = null
            activeUtteranceId = null
            configuredLanguage = null
            configuredSourceTags = emptyList()
            generation++
            shutdownEngineSafely(initializingBackend)
            initializingBackend = null
            shutdownEngineSafely(backend)
            backend = null
            startEngineLocked()
        }
    }

    override fun resetRetryBudget() {
        synchronized(lock) {
            consecutiveInitFailures = 0
            consecutiveSpeakFailures = 0
            if (status == JunctionSpeechStatus.UNSUPPORTED_LANGUAGE) {
                generation++
                configuredLanguage = null
                configuredSourceTags = emptyList()
                shutdownEngineSafely(backend)
                backend = null
                setStatusLocked(JunctionSpeechStatus.IDLE)
            }
        }
    }

    override fun onLocaleChanged() {
        if (launchConfigHolder.current.value.isUiTesting) return
        synchronized(lock) {
            if (status == JunctionSpeechStatus.READY || status == JunctionSpeechStatus.UNSUPPORTED_LANGUAGE) {
                refreshLanguageIfChangedLocked()
            }
        }
    }

    private fun startEngineLocked() {
        val attemptGen = ++generation
        configuredLanguage = null
        configuredSourceTags = emptyList()
        setStatusLocked(JunctionSpeechStatus.INITIALIZING)
        val created = runCatching {
            backendFactory.create(context) { createdBackend, initStatus ->
                onEngineInit(attemptGen, createdBackend, initStatus)
            }
        }.getOrNull()
        if (created == null) {
            failEngineLocked(failedEngine = null, countAsInitFailure = true)
        } else if (generation == attemptGen && status == JunctionSpeechStatus.INITIALIZING) {
            initializingBackend = created
        }
    }

    private fun onEngineInit(attemptGen: Long, createdBackend: JunctionSpeechBackend, initStatus: Int) {
        synchronized(lock) {
            if (attemptGen != generation) {
                shutdownEngineSafely(createdBackend)
            } else {
                initializingBackend = null
                if (initStatus != TextToSpeech.SUCCESS) {
                    failEngineLocked(failedEngine = createdBackend, countAsInitFailure = true)
                } else {
                    activateInitializedEngineLocked(createdBackend)
                }
            }
        }
    }

    private fun activateInitializedEngineLocked(createdBackend: JunctionSpeechBackend) {
        consecutiveInitFailures = 0
        backend = createdBackend
        createdBackend.setUtteranceListener(createUtteranceListener(createdBackend))
        createdBackend.setAudioAttributes(AndroidTextToSpeechBackendFactory.defaultNavigationAttributes())
        val resolved = configureLanguageLocked(createdBackend)
        if (resolved == null) {
            pendingPrompt = null
            setStatusLocked(JunctionSpeechStatus.UNSUPPORTED_LANGUAGE)
        } else {
            setStatusLocked(JunctionSpeechStatus.READY)
            val queued = pendingPrompt
            pendingPrompt = null
            if (queued != null) {
                speakWithLanguageLocked(createdBackend, queued, resolved)
            }
        }
    }

    private fun refreshLanguageIfChangedLocked() {
        val activeEngine = backend ?: return
        val currentTags = currentSourceTags()
        if (currentTags == configuredSourceTags) return
        val resolved = configureLanguageLocked(activeEngine, currentTags)
        if (resolved == null) {
            pendingPrompt = null
            setStatusLocked(JunctionSpeechStatus.UNSUPPORTED_LANGUAGE)
        } else {
            setStatusLocked(JunctionSpeechStatus.READY)
        }
    }

    private fun ensureLanguageConfiguredLocked(activeEngine: JunctionSpeechBackend): ResolvedSpeechLanguage? {
        val currentTags = currentSourceTags()
        val existing = configuredLanguage
        return when {
            currentTags == configuredSourceTags && existing != null && status == JunctionSpeechStatus.READY -> existing
            currentTags == configuredSourceTags && status == JunctionSpeechStatus.UNSUPPORTED_LANGUAGE -> null
            else -> {
                val resolved = configureLanguageLocked(activeEngine, currentTags)
                if (resolved == null) {
                    pendingPrompt = null
                    setStatusLocked(JunctionSpeechStatus.UNSUPPORTED_LANGUAGE)
                } else {
                    setStatusLocked(JunctionSpeechStatus.READY)
                }
                resolved
            }
        }
    }

    private fun configureLanguageLocked(
        activeEngine: JunctionSpeechBackend,
        sourceTags: List<String> = currentSourceTags()
    ): ResolvedSpeechLanguage? {
        val locales = sourceTags.map(Locale::forLanguageTag)
        val target = JunctionSpeechLocaleSelector.resolveAppTarget(locales)
        val resolved = JunctionSpeechLocaleSelector.selectBackendVoice(activeEngine, target)
        configuredSourceTags = sourceTags
        configuredLanguage = resolved
        return resolved
    }

    private fun speakWithLanguageLocked(
        activeEngine: JunctionSpeechBackend,
        prompt: JunctionSpeechPrompt,
        language: ResolvedSpeechLanguage
    ) {
        val text = JunctionCueFormatter.formatPrompt(context, prompt, language)
        val utteranceId = "$UTTERANCE_PREFIX${++utteranceSeq}"
        activeUtteranceId = utteranceId
        val result = runCatching {
            activeEngine.speak(text, TextToSpeech.QUEUE_FLUSH, utteranceId)
        }.getOrElse { TextToSpeech.ERROR }
        if (result != TextToSpeech.SUCCESS) {
            failEngineLocked(failedEngine = activeEngine, countAsInitFailure = false)
        }
    }

    private fun failEngineLocked(failedEngine: JunctionSpeechBackend?, countAsInitFailure: Boolean) {
        generation++
        initializingBackend = null
        backend = null
        pendingPrompt = null
        activeUtteranceId = null
        configuredLanguage = null
        configuredSourceTags = emptyList()
        if (countAsInitFailure) consecutiveInitFailures++ else consecutiveSpeakFailures++
        shutdownEngineSafely(failedEngine)
        setStatusLocked(JunctionSpeechStatus.FAILED)
    }

    private fun isRetryExhaustedLocked(): Boolean =
        consecutiveInitFailures >= MAX_ATTEMPTS || consecutiveSpeakFailures >= MAX_ATTEMPTS

    private fun currentSourceTags(): List<String> = appLocaleProvider.preferredLocales().map { it.toLanguageTag() }

    private fun shutdownEngineSafely(engine: JunctionSpeechBackend?) {
        if (engine == null) return
        engine.setUtteranceListener(null)
        runCatching { engine.stop() }
        runCatching { engine.shutdown() }
    }

    private fun setStatusLocked(next: JunctionSpeechStatus) {
        status = next
        statusState.value = next
    }

    internal companion object {
        const val MAX_ATTEMPTS = 3
        private const val UTTERANCE_PREFIX = "openhikes-junction-"
    }
}
