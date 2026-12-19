package app.openhikes.core.network

import java.io.File
import java.nio.file.attribute.BasicFileAttributes

/**
 * The real file system, counting the directory listings and the looks at files a [CacheDirectory]
 * makes, and running [beforeRemove] with each file just before it is removed, so a test can put a
 * rival trim exactly between a listing and a removal.
 */
internal class CountingCacheDisk(private val beforeRemove: (File) -> Unit = {}) : CacheDisk {
    var listings = 0
        private set
    var looks = 0
        private set

    override fun list(directory: File): Array<File>? {
        listings += 1
        return SystemCacheDisk.list(directory)
    }

    override fun attributes(file: File): BasicFileAttributes? {
        looks += 1
        return SystemCacheDisk.attributes(file)
    }

    override fun remove(file: File): Boolean {
        beforeRemove(file)
        return SystemCacheDisk.remove(file)
    }
}
