package app.openhikes.core.common.storage

/**
 * Where this launch keeps the hike library: in its databases on this device, or, when they could
 * not be opened, in a temporary stand-in that lasts only as long as the process.
 *
 * A temporary library is empty, and it is empty *successfully*: a read finds no hikes and no
 * photos rather than failing. Anything that treats what the library lacks as gone, and removes
 * files or records elsewhere because of it, asks [open] first and leaves them alone on
 * [LibraryStorageState.TEMPORARY]. The files the library could not open are left exactly as they
 * were, for a later version of OpenHikes that can read them.
 */
fun interface LibraryStorage {
    /**
     * Opens the library's databases if nothing has yet, off the caller's thread, and answers where
     * this launch keeps it. The answer does not change for the rest of the process.
     */
    suspend fun open(): LibraryStorageState
}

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
