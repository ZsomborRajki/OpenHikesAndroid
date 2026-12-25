package app.openhikes.core.location

import java.io.File
import java.io.IOException

/** Opens real journal handles whose `synchronize` fails as a test asks, before or instead of syncing. */
internal class FaultyHandleFactory(
    var failNextSynchronize: Boolean = false,
    var remainingSyncFailures: Int = 0,
    var failAllSynchronizes: Boolean = false
) : TrackJournalHandleFactory {
    var syncAttempts: Int = 0
        private set

    /** Runs once, when the next truncation is made: the moment after an Auto-Pause's cut. */
    var onNextTruncate: () -> Unit = {}

    var onNextClose: () -> Unit = {}

    override fun open(file: File): TrackJournalHandle {
        val delegate = FileTrackJournalHandle(file)
        return object : TrackJournalHandle {
            override fun seekToEnd(): Long = delegate.seekToEnd()

            override fun write(bytes: ByteArray) = delegate.write(bytes)

            override fun synchronize() {
                syncAttempts += 1
                val failureMessage = when {
                    failAllSynchronizes -> "Injected sustained fsync failure"
                    remainingSyncFailures > 0 -> {
                        remainingSyncFailures -= 1
                        "Injected transient fsync failure"
                    }
                    failNextSynchronize -> {
                        failNextSynchronize = false
                        "Injected fsync failure"
                    }
                    else -> null
                }
                if (failureMessage != null) throw IOException(failureMessage)
                delegate.synchronize()
            }

            override fun truncate(length: Long) {
                delegate.truncate(length)
                onNextTruncate.also { onNextTruncate = {} }()
            }

            override fun close() {
                delegate.close()
                onNextClose.also { onNextClose = {} }()
            }
        }
    }
}
