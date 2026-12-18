package app.openhikes.core.common.storage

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
 * - the recording engine: a recording is neither recovered nor started, so the journal of one under
 *   way stays on disk, unsaved and unfinished, until a launch whose library is durable saves it;
 * - Health Connect, which is neither filed with nor written to from the stand-in;
 * - the Trail widget's selected and pinned snapshots, which are neither pruned nor replaced;
 * - the launcher's recent-hike shortcuts, which are neither reordered, removed, nor disabled;
 * - a paired watch, which is offered no trail and whose trail check goes unanswered rather than
 *   being told every trail it keeps is gone;
 * - library backup and restore: a backup of the stand-in could replace a real one, and a restore
 *   keeps the archive's photo IDs, which are the kept library's own photo files.
 *
 * Anything new that reconciles disk, a system surface, or another device against the library joins
 * this list and asks the same question.
 */
fun interface LibraryStorage {
    /**
     * Opens the library's databases if nothing has yet, off the caller's thread, and answers where
     * this launch keeps it. The answer does not change for the rest of the process.
     */
    suspend fun open(): LibraryStorageState

    companion object {
        /** A library that is always on disk: the default of a component's tests. */
        val Durable: LibraryStorage = LibraryStorage { LibraryStorageState.DURABLE }
    }
}

/**
 * Whether what the library lacks this launch is really gone: `false` on a temporary launch, whose
 * empty stand-in says nothing about the hikes kept on disk. See [LibraryStorage].
 */
suspend fun LibraryStorage.isDurable(): Boolean = open() == LibraryStorageState.DURABLE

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
