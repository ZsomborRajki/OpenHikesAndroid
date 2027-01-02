package app.openhikes.core.data

import android.app.PendingIntent
import android.content.Intent
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.common.sync.DriveAccessDeniedException
import app.openhikes.core.common.sync.DriveAuthorization
import app.openhikes.core.common.sync.DriveConfigurationException
import app.openhikes.core.common.sync.DriveConnectionStore
import app.openhikes.core.common.sync.DriveFiles
import app.openhikes.core.common.sync.DriveGrant
import app.openhikes.core.common.sync.DriveStorageFullException
import app.openhikes.core.common.sync.DriveUnavailableException
import app.openhikes.core.model.DriveConnection
import app.openhikes.core.model.DriveSyncState
import app.openhikes.core.model.DriveSyncStatus
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import dagger.Lazy
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Optional two-way sync. Launches never open Google UI. Only an explicit tap in Backup may do so. */
interface DriveSync {
    val state: StateFlow<DriveSyncState>
    val consent: StateFlow<PendingIntent?>
    fun onAppForegrounded()
    fun connect()
    fun takeConsent(request: PendingIntent): Boolean
    fun answerConsent(reply: Intent?)
    fun disconnect()
}

/** Keep the Play client, Drive and the library lazy on the default, disconnected path. */
internal class DriveServices @Inject constructor(
    val authorization: DriveAuthorization<PendingIntent, Intent>,
    val files: DriveFiles,
    val reconciler: Lazy<DriveReconciler>,
    val network: TileNetworkPolicy,
    val library: LibraryStorage
)

@Singleton
internal class DefaultDriveSync @Inject constructor(
    private val connections: DriveConnectionStore,
    private val services: Lazy<DriveServices>,
    private val launchConfig: LaunchConfigHolder,
    private val clock: OpenHikesClock,
    @ApplicationScope private val scope: CoroutineScope,
    @IoDispatcher private val io: CoroutineDispatcher
) : DriveSync {
    private val status = MutableStateFlow(DriveSyncState())
    private val prompt = MutableStateFlow<PendingIntent?>(null)
    override val state = status.asStateFlow()
    override val consent = prompt.asStateFlow()

    private var running: Job? = null

    @Volatile
    private var answer: CompletableDeferred<Intent?>? = null

    override fun onAppForegrounded() = start(interactive = false)

    override fun connect() = start(interactive = true)

    @Synchronized
    private fun start(interactive: Boolean) {
        val config = launchConfig.current.value
        if (config.isUiTesting || config.useInMemoryDatabase || config.useIsolatedDataStore) return
        if (running?.isCompleted == false || status.value.status == DriveSyncStatus.DISCONNECT_FAILED) return
        answer = if (interactive) CompletableDeferred() else null
        running = scope.launch(io) {
            try {
                runSync(interactive)
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                show(DriveSyncStatus.RETRY)
            } catch (_: DriveUnavailableException) {
                show(DriveSyncStatus.UNAVAILABLE)
            } catch (_: DriveConfigurationException) {
                show(DriveSyncStatus.NOT_CONFIGURED)
            } catch (_: DriveAccessDeniedException) {
                show(DriveSyncStatus.RECONNECT)
            } catch (_: DriveStorageFullException) {
                show(DriveSyncStatus.STORAGE_FULL)
            } catch (_: IOException) {
                show(DriveSyncStatus.RETRY)
            } catch (_: RuntimeException) {
                // Refused storage, malformed provider replies and missing services leave sync off
                // or pending. A private route or access token must never end up in a log.
                show(DriveSyncStatus.RETRY)
            } finally {
                answer = null
                prompt.value = null
            }
        }
    }

    private suspend fun runSync(interactive: Boolean) {
        val saved = connections.read()
        if (saved == null && !interactive) return
        status.value = DriveSyncState(saved?.account, DriveSyncStatus.CONNECTING, saved?.lastSyncedMillis)
        val session = services.get()
        when {
            !session.library.isDurable() -> show(DriveSyncStatus.LIBRARY_UNAVAILABLE)
            !session.network.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed -> show(DriveSyncStatus.RETRY)
            else -> authorize(saved, interactive)?.let { transferWhileAllowed(session, saved, it) }
        }
    }

    /** Consent can outlast the first network decision. Cancel even a blocked upload on a later denial. */
    private suspend fun transferWhileAllowed(
        session: DriveServices,
        saved: DriveConnection?,
        access: DriveGrant.Access
    ) = coroutineScope {
        val network = session.network
        if (!network.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed) throw IOException()
        val observer = launch {
            network.conditions.collect {
                if (!network.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed) throw IOException()
            }
        }
        try {
            transferWithRefresh(saved, access)
        } finally {
            observer.cancel()
        }
    }

    private suspend fun transferWithRefresh(saved: DriveConnection?, access: DriveGrant.Access) {
        try {
            transfer(saved, access)
        } catch (_: DriveAccessDeniedException) {
            // A cached token can expire during a pass. Clear it once and ask silently for
            // exactly the same account. Never silently pick another one.
            services.get().authorization.invalidate(access.token)
            val linked = connections.read() ?: throw DriveAccessDeniedException()
            val renewed = authorize(linked, interactive = false) ?: return
            transfer(linked, renewed)
        }
    }

    private suspend fun authorize(saved: DriveConnection?, interactive: Boolean): DriveGrant.Access? {
        val authorization = services.get().authorization
        return when (val grant = authorization.request(saved?.account?.email)) {
            is DriveGrant.Access -> grant
            is DriveGrant.Consent -> {
                if (!interactive) throw DriveAccessDeniedException()
                val result = ask(grant.prompt)
                if (result == null) {
                    show(if (saved == null) DriveSyncStatus.OFF else DriveSyncStatus.RECONNECT)
                    null
                } else {
                    authorization.answer(result)
                }
            }
        }
    }

    private suspend fun ask(request: PendingIntent): Intent? {
        // Back can clear the requesting ViewModel before Play hands us the prompt.
        val result = answer?.takeUnless { it.isCompleted } ?: return null
        prompt.value = request
        return try {
            result.await()
        } finally {
            prompt.value = null
        }
    }

    override fun takeConsent(request: PendingIntent): Boolean = prompt.compareAndSet(request, null)

    override fun answerConsent(reply: Intent?) {
        answer?.complete(reply)
    }

    private suspend fun transfer(saved: DriveConnection?, access: DriveGrant.Access) {
        val session = services.get()
        val account = session.files.account(access)
        if (saved != null && account.id != saved.account.id) throw DriveAccessDeniedException()
        val connection = saved?.copy(account = account) ?: DriveConnection(account, UUID.randomUUID().toString())
        if (connection != saved) connections.write(connection)
        currentCoroutineContext().ensureActive()
        status.value = DriveSyncState(account, DriveSyncStatus.SYNCING, connection.lastSyncedMillis)
        session.reconciler.get().sync(connection, access)
        val last = clock.nowEpochMillis()
        connections.write(connection.copy(lastSyncedMillis = last))
        status.value = DriveSyncState(account, DriveSyncStatus.SYNCED, last)
    }

    /** Cancel blocked I/O before forgetting consent, and finish that write before any new launch. */
    @Synchronized
    override fun disconnect() {
        if (state.value.status == DriveSyncStatus.DISCONNECTING) return
        val previous = running
        previous?.cancel()
        show(DriveSyncStatus.DISCONNECTING)
        running = scope.launch(io) {
            previous?.join()
            try {
                connections.write(null)
                status.value = DriveSyncState()
            } catch (_: IOException) {
                show(DriveSyncStatus.DISCONNECT_FAILED)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                show(DriveSyncStatus.DISCONNECT_FAILED)
            }
        }
    }

    private fun show(next: DriveSyncStatus) = status.update { it.copy(status = next) }
}
