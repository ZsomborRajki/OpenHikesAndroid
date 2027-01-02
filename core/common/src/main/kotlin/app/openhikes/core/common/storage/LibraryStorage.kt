package app.openhikes.core.common.storage

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Where this launch keeps the hike library: in its databases on this device, or, when they could
 * not be opened, in a temporary stand-in that lasts only as long as the process.
 *
 * ## Absence is not deletion on a temporary launch
 *
 * A temporary library is empty, and it is empty *successfully*: a read finds no hikes and no
 * photos rather than failing. So every part of the app that acts on what the library lacks asks
 * [isDurable] first, and on a temporary launch leaves alone whatever it would otherwise delete,
 * overwrite, or tell another device to delete because "the hike is gone". The files the library
 * could not open are left exactly as they were, for a later version of OpenHikes that can read
 * them, and everything that refers to them has to survive until then. Today that is:
 *
 * - the orphaned-photo sweep at launch, which would read every photo as orphaned;
 * - the photo store, which keeps a temporary launch's photos in a folder of its own: some photo IDs
 *   are derived or kept rather than new, so a stand-in hike's photo can share its file name with a
 *   kept one, and writing or deleting it would reach the kept file;
 * - the recording engine, which records into its journal alone, sweeps no draft, and keeps a
 *   stopped recording in the journal, untouched, until a launch whose library is durable saves it;
 * - place edits, which never replace the recording journal’s shareable waypoint snapshot from the
 *   stand-in;
 * - Health Connect, which is neither filed with nor written to from the stand-in;
 * - Google Drive sync, which neither asks for access nor reads, writes or deletes hikes or
 *   their sync records on either side while the library is unavailable;
 * - the Trail widget's selected and pinned snapshots, which are neither pruned, replaced, nor added to;
 * - the launcher's recent-hike shortcuts, which are neither reordered, removed, disabled, nor enabled;
 * - a paired watch, which is offered no trail and whose trail check goes unanswered rather than
 *   being told every trail it keeps is gone. Nor is it asked for such a check: the hikes the stand-in
 *   lacks were not deleted;
 * - the walks a paired watch recorded on its own, which are neither stored nor acknowledged: an
 *   acknowledgment lets the watch delete its only copy, so it keeps each and offers it again;
 * - library backup and restore: a backup of the stand-in could replace a real one, and a restore
 *   keeps the archive's photo IDs, which are the kept library's own photo files. Recovery from
 *   confirmed corruption imports into its own files and keeps the original library and photos. A
 *   backup an earlier launch left unfinished is not reported until the library opens;
 * - *Background Trail Tracking*, which neither forgets its armed trail because the hike reads as
 *   gone, nor arms another, nor confirms an arrival at the line, so it starts no walk on a hike the
 *   stand-in lacks;
 * - *Resume* on a hike reminder, which neither calls a followed trail's walk over nor opens the page
 *   that says a hike is no longer in the library;
 * - the first-run tips, which would otherwise read the empty stand-in as a new hiker's library, and
 *   a tap on Record or Make a Trail would keep the hiker as a new one for every later launch.
 * - the map tiles hikes keep: deleting or editing a stand-in hike lets go of no kept tile, and the
 *   browsed-tile keeper keeps nothing for the stand-in's hikes. Deleting the tiles from a hike's
 *   page or Settings still works, since the tiles are outside the databases;
 * - the links hikes are shared by: none is made or stopped, and none is taken for a deleted hike's,
 *   since the keys that stop them are kept beside the library;
 * - the thinned map lines kept from one launch to the next, which are neither read, replaced, nor
 *   deleted: they are the kept hikes', and the stand-in has none of those hikes. Only a hiker who has
 *   the original files of a recovered library removed takes them along: they can be made again.
 * - Trail Maker's stored draft and recent stops: on a temporary launch the draft repository neither
 *   reads from nor writes or clears the stand-in, leaving any real draft on disk untouched and
 *   refusing Keep for Later so the hiker is never led to believe a drawing was stored.
 *
 * ## Nothing is added that would look saved
 *
 * The other way round, a hike added on a temporary launch would be shown as saved and be gone at
 * the next one. The hike repository the app binds refuses every way a hike comes in (a GPX file or
 * hike archive, a shared link, a community trail, Trail Maker, a walk recorded on a paired watch)
 * and says so, and a restore refuses as above. A recording is the one hike that still comes in:
 * the recording engine keeps it in its own journal, outside the databases, makes no draft in the
 * stand-in, and on Stop says the hike is kept rather than saved, until a launch whose library is
 * durable saves it as that launch would have. Settings, offline maps, and other state kept outside
 * the library's databases are real and stay.
 *
 * ## Nothing is called gone, or the library empty
 *
 * A screen that would say a hike is gone, or that there is none, because the stand-in lacks it says
 * instead that the saved hikes could not be opened (`LibraryUnavailableNotice` in `:core:ui`, one
 * wording for all of them). It combines [unavailability] with what it reads, so it says neither
 * before the databases were tried. Today that is:
 *
 * - hike details, which a widget, a launcher shortcut or a restored back stack still opens;
 * - My Hikes: its list and how many hikes it counts, its *History*, and *Totals*;
 * - Settings' *Back Up* and *Restore*, which are off and say so in the words a refused backup does,
 *   and *Storage*, which still counts the photos kept on disk;
 * - a place's page, a walk's summary and share editor, and *Edit Route*, which a restored
 *   back stack opens;
 * - the home map's search, which cannot say whether a saved hike matches;
 * - a shared hike's page and a community trail's preview, which cannot say whether the hike is saved
 *   already, and offer no adding, which would be refused;
 * - the setup screen of a Trail widget, which has no hike to pin.
 *
 * ## Adding a consumer
 *
 * Anything that deletes, clears, unpins, replaces, or tells another process or device to forget
 * something because the library lacks a hike, or that adds to the library, asks [isDurable] first
 * and on a temporary launch does nothing (or refuses and says why), joins this list, and has a test
 * on a temporary launch that fails without the check. Typical cases: forgetting an armed or
 * followed trail whose hike is missing, pruning a widget's snapshots, releasing offline map tiles
 * kept for a hike, and answering a watch about trails it keeps. So does a screen that says a hike is
 * not there. A test of such a consumer passes a [LibraryStorage] answering
 * [LibraryStorageState.TEMPORARY].
 */
fun interface LibraryStorage {
    /**
     * Opens the library's databases if nothing has yet, off the caller's thread, and answers where
     * this launch keeps it. The answer does not change for the rest of the process.
     */
    suspend fun open(): LibraryStorageState

    /** Whether corruption or loss was confirmed and recovery from a verified backup is available. */
    suspend fun canRecoverCorruption(): Boolean = false

    /**
     * Whether the phone has no storage left to speak of. That alone can keep the databases from
     * opening, and on a launch that did open them nothing can be saved, so the hiker is told of it
     * on either. Space comes and goes while the app runs: each call looks again.
     */
    suspend fun isPhoneFull(): Boolean = false

    companion object {
        const val LINE_DIRECTORY_NAME = "library-lines"
        const val PHOTO_DIRECTORY_NAME = "hike_photos"

        /** A library that is always on disk: the default of a component's tests. */
        val Durable: LibraryStorage = LibraryStorage { LibraryStorageState.DURABLE }
    }
}

/**
 * Whether what the library lacks this launch is really gone: `false` on a temporary launch, whose
 * empty stand-in says nothing about the hikes kept on disk. See [LibraryStorage].
 */
suspend fun LibraryStorage.isDurable(): Boolean = open() == LibraryStorageState.DURABLE

/**
 * Whether the hikes on this device could not be opened, for a screen to say so where it would
 * otherwise call one gone, or the library empty. Emits once, when that is known: combined with what
 * the screen reads from the library, it keeps it from saying either before then.
 */
fun LibraryStorage.unavailability(): Flow<Boolean> = flow { emit(!isDurable()) }

/** The answer [LibraryStorage.open] gives for the rest of the process. */
enum class LibraryStorageState {
    /** The library is in its databases on this device: what is saved now is there next launch. */
    DURABLE,

    /**
     * The databases on this device could not be opened, so this launch runs on an empty library
     * in memory. Nothing saved this launch survives it; the files on disk were left untouched.
     */
    TEMPORARY
}

/**
 * Why a hike was not added on a temporary launch: it would have gone into the stand-in and been gone
 * at the next launch, after the hiker had been shown it as saved.
 */
class LibraryUnavailableException :
    IllegalStateException("The hike library could not be opened this launch; nothing was added to it.")
