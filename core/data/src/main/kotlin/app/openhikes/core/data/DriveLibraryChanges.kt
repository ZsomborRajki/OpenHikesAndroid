package app.openhikes.core.data

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.RouteCoordinate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The app connects these hooks to the same walk controller as a local edit or deletion. */
class DriveWalks(
    val isActive: (HikeId) -> Boolean,
    val onDeleted: (HikeId) -> Unit,
    val onRerouted: (HikeId, List<RouteCoordinate>) -> Unit,
    val commitFollow: suspend (HikeId, Boolean, suspend () -> Boolean) -> Boolean
)

/** A deleted hike leaves the map and every screen of it, even if the shell was being recreated. */
@Singleton
class DriveLibraryChanges @Inject constructor() {
    private val pending = MutableStateFlow<Set<HikeId>>(emptySet())
    val deleted = pending.asStateFlow()

    @Volatile
    var editing: Set<HikeId> = emptySet()

    // A detail screen can hold a draft even when another route covers it. Each open copy
    // releases only its own draft, independently of the shell's route editors.
    private val renames = MutableStateFlow<Map<Any, HikeId>>(emptyMap())

    fun beginRename(id: HikeId): AutoCloseable {
        val owner = Any()
        renames.update { it + (owner to id) }
        return AutoCloseable { renames.update { it - owner } }
    }

    fun isEditing(id: HikeId): Boolean = id in editing || id in renames.value.values

    internal fun removed(id: HikeId) = pending.update { it + id }

    fun handled(ids: Set<HikeId>) = pending.update { it - ids }
}

/** Keep the same device-side effects as a local edit or deletion without filing a new recording. */
internal interface DriveLibraryEffects {
    suspend fun applyChange(id: HikeId, change: suspend () -> Boolean): Boolean
    fun stopLinks(id: HikeId)
    suspend fun deleted(id: HikeId)
    suspend fun rerouted(id: HikeId, route: List<RouteCoordinate>)
}

internal class PhoneDriveLibraryEffects @Inject constructor(
    private val health: HealthConnectHikeExport,
    private val lines: LibraryLineStore,
    private val tiles: KeptTileStore,
    private val links: HikeLinkRepository,
    private val changes: DriveLibraryChanges
) : DriveLibraryEffects {
    override suspend fun applyChange(id: HikeId, change: suspend () -> Boolean): Boolean =
        health.fileChange(id, change, committed = { it }, unchanged = { !it })

    override fun stopLinks(id: HikeId) {
        links.onHikeDeleted(id)
    }

    override suspend fun deleted(id: HikeId) {
        changes.removed(id)
        lines.forget(id)
        tiles.releaseHike(id)
    }

    override suspend fun rerouted(id: HikeId, route: List<RouteCoordinate>) {
        tiles.releaseOutside(id, KeptTileCorridor.around(route))
    }
}
