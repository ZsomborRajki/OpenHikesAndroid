package app.openhikes.core.testing

import app.openhikes.core.common.watch.WatchTrailStampStore
import java.io.IOException

class FakeWatchTrailStampStore(var last: Long = 0L) : WatchTrailStampStore {
    var fails = false

    override suspend fun update(next: (Long) -> Long): Long {
        if (fails) throw IOException("No storage")
        last = next(last)
        return last
    }
}
