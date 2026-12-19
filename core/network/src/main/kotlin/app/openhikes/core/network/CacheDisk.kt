package app.openhikes.core.network

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/**
 * The file system calls a [CacheDirectory] makes to sweep and trim its directory: one listing, one
 * look at a file's attributes, one removal. Production uses [SystemCacheDisk]; tests wrap it to count
 * the calls and to put a rival trim exactly between a listing and a removal.
 */
internal interface CacheDisk {
    /** The entries of [directory], or `null` when it cannot be listed. */
    fun list(directory: File): Array<File>?

    /** [file]'s attributes from one look, or `null` when it is gone. */
    fun attributes(file: File): BasicFileAttributes?

    /**
     * Removes [file]; `true` when it is gone afterwards, whether removed now or already gone, and
     * `false` only when it is still there.
     */
    fun remove(file: File): Boolean
}

internal object SystemCacheDisk : CacheDisk {
    override fun list(directory: File): Array<File>? = directory.listFiles()

    override fun attributes(file: File): BasicFileAttributes? = try {
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
    } catch (_: IOException) {
        null
    }

    override fun remove(file: File): Boolean = try {
        Files.deleteIfExists(file.toPath())
        true
    } catch (_: IOException) {
        false
    }
}
