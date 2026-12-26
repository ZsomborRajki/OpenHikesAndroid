package app.openhikes.core.testing

import app.openhikes.core.common.sync.DriveConnectionStore
import app.openhikes.core.model.DriveConnection
import java.io.IOException

class FakeDriveConnectionStore(var connection: DriveConnection? = null) : DriveConnectionStore {
    var reads = 0
    var failWrite = false

    override suspend fun read(): DriveConnection? {
        reads++
        return connection
    }

    override suspend fun write(connection: DriveConnection?) {
        if (failWrite) throw IOException("Write failed")
        this.connection = connection
    }
}
