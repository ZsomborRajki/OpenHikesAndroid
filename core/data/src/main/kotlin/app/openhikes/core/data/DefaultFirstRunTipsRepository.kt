package app.openhikes.core.data

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.datastore.FirstRunTipsStore
import app.openhikes.core.model.CreationTipsAudience
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsState
import app.openhikes.core.model.TipLaunch
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Serialized, device-local implementation of [FirstRunTipsRepository].
 *
 * All mutations flow through a single FIFO command channel so rapid transitions (such as tapping
 * Record on an empty library right before a hike save triggers a library update) preserve strict
 * ordering and never race with disk I/O.
 */
@Singleton
internal class DefaultFirstRunTipsRepository @Inject constructor(
    private val store: FirstRunTipsStore,
    private val launchConfigHolder: LaunchConfigHolder,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : FirstRunTipsRepository {
    private sealed interface TipCommand {
        data class LaunchConfigChanged(val config: LaunchConfig) : TipCommand
        data class LibraryObserved(val holdsAHike: Boolean) : TipCommand
        data class CreationPillUsed(val tip: FirstRunTip) : TipCommand
        data class RetireTip(val tip: FirstRunTip) : TipCommand
    }

    private val commands = Channel<TipCommand>(Channel.UNLIMITED)
    private val stateFlow = MutableStateFlow(FirstRunTipsState.Disabled)
    override val state: StateFlow<FirstRunTipsState> = stateFlow.asStateFlow()

    private var currentConfig: LaunchConfig = launchConfigHolder.current.value
    private var storeFailed: Boolean = false
    private var hasLoadedStore: Boolean = false
    private var retiredTips: Set<FirstRunTip> = emptySet()
    private var audience: CreationTipsAudience = CreationTipsAudience()
    private var latestObservedHoldsAHike: Boolean? = null
    private val pendingEarlyRetirements = LinkedHashSet<FirstRunTip>()

    init {
        applicationScope.launch {
            launchConfigHolder.current.collect { config ->
                commands.trySend(TipCommand.LaunchConfigChanged(config))
            }
        }
        applicationScope.launch {
            for (command in commands) {
                processCommand(command)
            }
        }
    }

    override fun onLibraryObserved(holdsAHike: Boolean) {
        commands.trySend(TipCommand.LibraryObserved(holdsAHike))
    }

    override fun onCreationPillUsed(tip: FirstRunTip) {
        commands.trySend(TipCommand.CreationPillUsed(tip))
    }

    override fun markUsed(tip: FirstRunTip) {
        commands.trySend(TipCommand.RetireTip(tip))
    }

    override fun dismiss(tip: FirstRunTip) {
        commands.trySend(TipCommand.RetireTip(tip))
    }

    private suspend fun processCommand(command: TipCommand) {
        when (command) {
            is TipCommand.LaunchConfigChanged -> handleLaunchConfigChanged(command.config)
            is TipCommand.LibraryObserved -> handleLibraryObserved(command.holdsAHike)
            is TipCommand.CreationPillUsed -> handleCreationPillUsed(command.tip)
            is TipCommand.RetireTip -> handleRetireTip(command.tip)
        }
    }

    private suspend fun handleLaunchConfigChanged(config: LaunchConfig) {
        currentConfig = config
        val launch = TipLaunch.resolve(
            isUiTesting = config.isUiTesting,
            showsTips = config.showsTips,
            storeFailed = storeFailed
        )
        if (launch == TipLaunch.OFF) {
            stateFlow.value = FirstRunTipsState.Disabled
            return
        }
        if (!hasLoadedStore) {
            loadStoreAndApplyBufferedState()
        } else {
            publishEnabledState()
        }
    }

    private suspend fun loadStoreAndApplyBufferedState() {
        val snapshot = try {
            withContext(ioDispatcher) { store.readSnapshot() }
        } catch (_: IOException) {
            storeFailed = true
            stateFlow.value = FirstRunTipsState.Disabled
            return
        }
        hasLoadedStore = true
        retiredTips = snapshot.retiredTips + pendingEarlyRetirements
        audience = CreationTipsAudience(isNewHiker = snapshot.isNewHiker)

        val toPersist = LinkedHashSet(pendingEarlyRetirements)
        pendingEarlyRetirements.clear()

        val observed = latestObservedHoldsAHike
        if (observed != null) {
            val outcome = audience.onLibraryLoaded(holdsAHike = observed)
            audience = outcome.audience
            if (outcome.retiresCreationTips) {
                retiredTips = retiredTips + CreationTipsAudience.CreationTips
                toPersist.addAll(CreationTipsAudience.CreationTips)
            }
        }
        publishEnabledState()
        if (toPersist.isNotEmpty()) {
            persistRetirements(toPersist)
        }
    }

    private suspend fun handleLibraryObserved(holdsAHike: Boolean) {
        latestObservedHoldsAHike = holdsAHike
        if (!isActiveAndLoaded()) return
        val outcome = audience.onLibraryLoaded(holdsAHike = holdsAHike)
        if (outcome.audience == audience && !outcome.retiresCreationTips) return
        audience = outcome.audience
        if (outcome.retiresCreationTips) {
            retiredTips = retiredTips + CreationTipsAudience.CreationTips
        }
        publishEnabledState()
        if (outcome.retiresCreationTips) {
            persistRetirements(CreationTipsAudience.CreationTips)
        }
    }

    private suspend fun handleCreationPillUsed(tip: FirstRunTip) {
        if (!isActiveAndLoaded()) {
            pendingEarlyRetirements.add(tip)
            return
        }
        val outcome = audience.onCreationPillUsed()
        audience = outcome.audience
        val newlyRetired = tip !in retiredTips
        retiredTips = retiredTips + tip
        publishEnabledState()
        if (outcome.becameNewHiker) {
            persistNewHiker(retireTip = tip)
        } else if (newlyRetired) {
            persistRetirements(setOf(tip))
        }
    }

    private suspend fun handleRetireTip(tip: FirstRunTip) {
        if (!isActiveAndLoaded()) {
            pendingEarlyRetirements.add(tip)
            return
        }
        if (tip in retiredTips) return
        retiredTips = retiredTips + tip
        publishEnabledState()
        persistRetirements(setOf(tip))
    }

    private fun isActiveAndLoaded(): Boolean {
        val launch = TipLaunch.resolve(
            isUiTesting = currentConfig.isUiTesting,
            showsTips = currentConfig.showsTips,
            storeFailed = storeFailed
        )
        return launch != TipLaunch.OFF && hasLoadedStore
    }

    private fun publishEnabledState() {
        stateFlow.value = FirstRunTipsState(
            isEnabled = true,
            retiredTips = retiredTips,
            audience = audience
        )
    }

    private suspend fun persistRetirements(tips: Set<FirstRunTip>) {
        try {
            withContext(ioDispatcher) { store.retireTips(tips) }
        } catch (_: IOException) {
            // Keep in-memory retirement for this session even if disk persistence fails.
        }
    }

    private suspend fun persistNewHiker(retireTip: FirstRunTip) {
        try {
            withContext(ioDispatcher) { store.markNewHiker(retireTip = retireTip) }
        } catch (_: IOException) {
            // Keep in-memory state for this session even if disk persistence fails.
        }
    }
}
