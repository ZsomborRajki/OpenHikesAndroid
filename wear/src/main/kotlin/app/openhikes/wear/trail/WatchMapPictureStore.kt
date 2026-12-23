package app.openhikes.wear.trail

import android.content.Context
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.model.TileAddress
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Where the watch keeps the map pictures of its trails ([app.openhikes.core.model.WatchTrailMap]). */
interface WatchMapPictureStore {
    /** The squares there is a picture of. Never called while one is written: it also tidies up. */
    suspend fun held(): Set<TileAddress>

    /** The encoded picture of [square], or `null` when there is none to read. */
    suspend fun read(square: TileAddress): ByteArray?

    /** Keeps [image] as the picture of [square]; `false` when it could not be written. */
    suspend fun write(square: TileAddress, image: ByteArray): Boolean

    /** Deletes [squares]. */
    suspend fun delete(squares: Collection<TileAddress>)
}

/**
 * One small file for each square in `noBackupFilesDir`, beside the trails, which no backup or device
 * transfer reads. A picture is written aside and renamed into place, so a crash leaves a whole one
 * or none; [held] deletes what such a crash left aside. Unlike a trail it is not synced to the disk:
 * one that a power loss damages does not decode, and is asked for again.
 */
@Singleton
class FileWatchMapPictureStore internal constructor(
    private val directory: File,
    private val ioDispatcher: CoroutineDispatcher
) : WatchMapPictureStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(File(context.noBackupFilesDir, DIRECTORY), ioDispatcher)

    override suspend fun held(): Set<TileAddress> = withContext(ioDispatcher) {
        val (staged, names) = directory.list().orEmpty().partition { it.endsWith(STAGING) }
        staged.forEach { File(directory, it).delete() }
        names.mapNotNull(::squareOf).toSet()
    }

    override suspend fun read(square: TileAddress): ByteArray? = withContext(ioDispatcher) {
        try {
            fileOf(square).readBytes()
        } catch (_: IOException) {
            null
        }
    }

    override suspend fun write(square: TileAddress, image: ByteArray): Boolean = withContext(ioDispatcher) {
        val staging = File(directory, "${nameOf(square)}$STAGING")
        try {
            Files.createDirectories(directory.toPath())
            staging.writeBytes(image)
            Files.move(staging.toPath(), fileOf(square).toPath(), StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (_: IOException) {
            staging.delete()
            false
        }
    }

    override suspend fun delete(squares: Collection<TileAddress>) {
        withContext(ioDispatcher) { squares.forEach { fileOf(it).delete() } }
    }

    private fun fileOf(square: TileAddress) = File(directory, nameOf(square))

    private fun nameOf(square: TileAddress) = "${square.z}-${square.x}-${square.y}$EXTENSION"

    private fun squareOf(name: String): TileAddress? {
        val numbers = name.removeSuffix(EXTENSION).split('-').mapNotNull(String::toIntOrNull)
        val square = numbers.takeIf { it.size == ADDRESS_NUMBERS }?.let { (z, x, y) -> TileAddress(z, x, y) }
        // Written back out it must be the same name: anything else is not a file of this store's.
        return square?.takeIf { it.isValid && nameOf(it) == name }
    }

    companion object {
        const val DIRECTORY = "trail-maps"
        private const val EXTENSION = ".webp"
        private const val STAGING = ".tmp"
        private const val ADDRESS_NUMBERS = 3
    }
}
