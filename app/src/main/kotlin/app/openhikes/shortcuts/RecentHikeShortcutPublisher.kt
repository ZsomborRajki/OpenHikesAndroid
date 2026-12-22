package app.openhikes.shortcuts

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import app.openhikes.MainActivity
import app.openhikes.R
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.RecentHikeShortcut
import app.openhikes.core.model.RecentHikeShortcuts
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Publishes launcher shortcuts to the hikes the hiker opened most recently, as the newest
 * [RecentHikeShortcuts.MAX_RECENT_HIKES] dynamic shortcuts beside the static ones in
 * `res/xml/shortcuts.xml`.
 *
 * A hike counts as opened when its screen claims the map, the same signal the Trail widget follows.
 * Each shortcut opens the hike through the read-only `openhikes://hike/<id>` link, so it can never
 * act on a recording. The list is reconciled with the library: a renamed hike's shortcut follows
 * the new title, and a deleted hike's shortcut is removed, and disabled wherever it was pinned. A
 * hike that comes back under the same id (a library restore keeps ids) has its pin enabled again.
 *
 * Shortcuts stay on the device. Only `androidx.core` publishes them; the Google Shortcuts
 * Integration library, which would push them to Google, is deliberately not used.
 *
 * On a launch whose library could not be opened ([LibraryStorage]) the shortcuts are left as they
 * are: reconciled with the empty stand-in, every one would be removed and every pin disabled as
 * deleted, and a hike opened from it would push real ones off the list.
 */
@Singleton
class RecentHikeShortcutPublisher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val hikeRepository: HikeRepository,
    private val mapClaimCoordinator: MapClaimCoordinator,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope,
    private val libraryStorage: LibraryStorage = LibraryStorage.Durable
) {
    private val started = AtomicBoolean(false)
    private val publishLock = Mutex()

    /** Whether Android refused a change, which it does past its limit for an app in the background. */
    private val changeRefused = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        applicationScope.launch {
            if (!libraryStorage.isDurable()) return@launch
            launch {
                mapClaimCoordinator.activeClaim
                    .map { it?.selectedHikeId }
                    // Before the nulls go: a hike opened again after its screen closed is opened
                    // anew, so one deleted and restored in between is offered again.
                    .distinctUntilChanged()
                    .filterNotNull()
                    .collect(::onHikeOpened)
            }
            launch {
                hikeRepository.hikes
                    .distinctUntilChangedBy { library ->
                        library.map { LibraryEntry(it.id, it.displayTitle, it.isRecording) }
                    }
                    .collect(::reconcile)
            }
        }
    }

    /** Makes a change Android refused in the background, now that its limit is lifted. */
    fun onAppForegrounded() {
        if (!changeRefused.getAndSet(false)) return
        applicationScope.launch { reconcile(hikeRepository.hikes.first()) }
    }

    private suspend fun onHikeOpened(hikeId: HikeId) {
        val library = hikeRepository.hikes.first()
        val opened = library.firstOrNull { it.id == hikeId }
        if (opened == null || opened.isRecording) return
        publish(library) { recent -> RecentHikeShortcuts.afterOpening(recent, hikeId) }
    }

    private suspend fun reconcile(library: List<HikeSummary>) {
        publish(library) { recent -> recent }
        withContext(ioDispatcher) {
            publishLock.withLock { reconcilePinned(library) }
        }
    }

    private suspend fun publish(library: List<HikeSummary>, reorder: (List<HikeId>) -> List<HikeId>) {
        withContext(ioDispatcher) {
            publishLock.withLock {
                val published = ShortcutManagerCompat.getDynamicShortcuts(context)
                    .sortedBy { it.rank }
                    .mapNotNull { info ->
                        val hikeId = RecentHikeShortcuts.hikeIdOf(info.id) ?: return@mapNotNull null
                        RecentHikeShortcut(hikeId, info.shortLabel.toString())
                    }
                val wanted = RecentHikeShortcuts.resolve(
                    recent = reorder(published.map { it.hikeId }),
                    library = library,
                    fallbackLabel = context.getString(R.string.shortcut_hike_fallback_label)
                )
                if (wanted != published) {
                    val accepted = ShortcutManagerCompat.setDynamicShortcuts(
                        context,
                        wanted.mapIndexed { rank, shortcut -> shortcut.toShortcutInfo(rank) }
                    )
                    if (!accepted) changeRefused.set(true)
                }
            }
        }
    }

    /**
     * Keeps shortcuts the hiker pinned to the home screen truthful after they leave the recent list:
     * a renamed hike's pin is relabelled, a deleted hike's pin is disabled with a short reason, and
     * the pin of a hike that is back is enabled again.
     *
     * Android calls a pin the hiker or the launcher has removed no longer pinned, so it is not here
     * and stays gone. Reading the pins costs nothing against Android's limit on shortcut updates;
     * [ShortcutManagerCompat.updateShortcuts], which it does limit for an app in the background, is
     * called only when a pin has to change. One refused there leaves a returned hike's pin working
     * under its old name until the app is next in the foreground ([onAppForegrounded]).
     */
    private fun reconcilePinned(library: List<HikeSummary>) {
        val libraryIds = library.mapTo(HashSet()) { it.id }
        val pinned = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
        val deleted = pinned.filter { info ->
            info.isEnabled && RecentHikeShortcuts.hikeIdOf(info.id)?.let { it !in libraryIds } == true
        }
        if (deleted.isNotEmpty()) {
            ShortcutManagerCompat.disableShortcuts(
                context,
                deleted.map { it.id },
                context.getString(R.string.shortcut_hike_deleted)
            )
        }
        val current = pinned.mapNotNull { info -> currentShortcut(info, library)?.let { info to it } }
        val returned = current.filter { (info, _) -> !info.isEnabled }.map { (_, shortcut) -> shortcut }
        val renamed = current
            .filter { (info, shortcut) -> info.isEnabled && "${info.shortLabel}" != "${shortcut.shortLabel}" }
            .map { (_, shortcut) -> shortcut }
        if (returned.isNotEmpty()) {
            ShortcutManagerCompat.enableShortcuts(context, returned)
        }
        // Enabling changes nothing else about a pin, so a returned one is always written in full: its
        // hike may have come back under another name.
        val outdated = returned + renamed
        if (outdated.isNotEmpty()) {
            if (!ShortcutManagerCompat.updateShortcuts(context, outdated)) changeRefused.set(true)
        }
    }

    /** What [pinned] should be now, or `null` when it opens no finished hike in [library]. */
    private fun currentShortcut(pinned: ShortcutInfoCompat, library: List<HikeSummary>): ShortcutInfoCompat? =
        RecentHikeShortcuts.hikeIdOf(pinned.id)?.let { hikeId ->
            RecentHikeShortcuts.resolve(
                recent = listOf(hikeId),
                library = library,
                fallbackLabel = context.getString(R.string.shortcut_hike_fallback_label)
            ).firstOrNull()?.toShortcutInfo(rank = pinned.rank)
        }

    private fun RecentHikeShortcut.toShortcutInfo(rank: Int): ShortcutInfoCompat {
        val intent = Intent(Intent.ACTION_VIEW, deepLinkUri.toUri(), context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return ShortcutInfoCompat.Builder(context, shortcutId)
            .setShortLabel(label)
            .setLongLabel(label)
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_hike))
            .setIntent(intent)
            .setRank(rank)
            .build()
    }

    /** The parts of a library row the shortcuts show, so a recording's live figures don't churn them. */
    private data class LibraryEntry(val id: HikeId, val title: String, val isRecording: Boolean)
}
