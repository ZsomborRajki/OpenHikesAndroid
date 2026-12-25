package app.openhikes.wear.trail

import app.openhikes.core.model.TileAddress

/** Keeps the map pictures in memory, with optional failure injection. */
internal class InMemoryWatchMapPictureStore : WatchMapPictureStore {
    val pictures = mutableMapOf<TileAddress, ByteArray>()
    var failWrite = false

    override suspend fun held(): Set<TileAddress> = pictures.keys.toSet()

    override suspend fun read(square: TileAddress): ByteArray? = pictures[square]

    override suspend fun write(square: TileAddress, image: ByteArray): Boolean {
        if (!failWrite) pictures[square] = image
        return !failWrite
    }

    override suspend fun delete(squares: Collection<TileAddress>) {
        pictures -= squares.toSet()
    }
}
