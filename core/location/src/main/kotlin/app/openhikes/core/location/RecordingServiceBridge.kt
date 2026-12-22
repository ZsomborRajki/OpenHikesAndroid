package app.openhikes.core.location

import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Seam decoupling recording engine lifecycle from [RecordingForegroundService] intent dispatch.
 */
interface RecordingServiceBridge {
    /**
     * Asks for the service and returns once it runs in the foreground. Android refuses it in two
     * places, the request itself and the `startForeground` the service answers it with, and either
     * refusal is thrown here as Android threw it: an [IllegalStateException] or a [SecurityException].
     *
     * A caller cancelled meanwhile hears the answer all the same, so that it can still put right
     * what it began. The wait is short: Android ends the app if a service it was asked for does not
     * answer within seconds.
     */
    suspend fun ensureStarted()

    fun stopService()
}

/**
 * Between a `startForegroundService` request and the `startForeground` that [RecordingForegroundService]
 * answers it with.
 *
 * It keeps a stop from overtaking the answer: Android crashes the app when a service started that
 * way is stopped before it promotes itself, which a location registration refused right after the
 * start request would otherwise do. A stop asked for while a start is pending is held, and the
 * service stops itself as soon as it has promoted; a newer start request withdraws the held stop.
 *
 * And it carries the answer back to whoever asked, since a start Android accepted can still be
 * refused there: with location allowed only while using the app, the `location` type is. Two can be
 * asked for at once, by a recording and by a trail, one in the background and one from the screen.
 * Once the service is in the foreground it is there for both; a refusal is only the oldest one's,
 * since the service answers starts in the order they were made and the next may be allowed.
 */
@Singleton
class RecordingServicePromotionGate @Inject constructor() {
    private val lock = Any()
    private val pending = mutableListOf<CompletableDeferred<RuntimeException?>>()
    private var stopWhenPromoted = false

    /** Records a start request; returns what completes with the service's answer, `null` once it promoted. */
    fun startRequested(): CompletableDeferred<RuntimeException?> = synchronized(lock) {
        stopWhenPromoted = false
        CompletableDeferred<RuntimeException?>().also(pending::add)
    }

    /** The platform refused [request] itself, so the service will not answer it; an earlier one still stands. */
    fun startRefused(request: CompletableDeferred<RuntimeException?>) = synchronized(lock) {
        pending -= request
    }

    /** Whether the service may be stopped now; when not, the stop is held until it promotes. */
    fun stopNowOrWhenPromoted(): Boolean = synchronized(lock) {
        if (pending.isNotEmpty()) stopWhenPromoted = true
        pending.isEmpty()
    }

    /** Called once the service has promoted itself; answers whether a held stop is due. */
    fun promoted(): Boolean {
        val answered: List<CompletableDeferred<RuntimeException?>>
        val stopDue: Boolean
        synchronized(lock) {
            answered = pending.toList()
            pending.clear()
            stopDue = stopWhenPromoted
            stopWhenPromoted = false
        }
        answered.forEach { it.complete(null) }
        return stopDue
    }

    /** Called when Android refused the promotion with [refusal]; a held stop waits on for a start still pending. */
    fun refused(refusal: RuntimeException) {
        val answered = synchronized(lock) {
            pending.removeFirstOrNull().also { if (pending.isEmpty()) stopWhenPromoted = false }
        }
        answered?.complete(refusal)
    }
}

@Singleton
internal class AndroidRecordingServiceBridge @Inject constructor(
    @ApplicationContext private val context: Context,
    private val promotionGate: RecordingServicePromotionGate
) : RecordingServiceBridge {
    override suspend fun ensureStarted() {
        val request = requestStart()
        val refusal = withContext(NonCancellable) { request.await() }
        if (refusal != null) throw refusal
    }

    private fun requestStart(): CompletableDeferred<RuntimeException?> {
        val intent = Intent(context, RecordingForegroundService::class.java).apply {
            action = RecordingForegroundService.ACTION_START
        }
        val request = promotionGate.startRequested()
        try {
            // Android can also turn a start down without throwing, for an app it restricts: no
            // service comes then, and none would answer.
            checkNotNull(context.startForegroundService(intent)) { "Android did not start the location service" }
        } catch (error: IllegalStateException) {
            promotionGate.startRefused(request)
            throw error
        } catch (error: SecurityException) {
            promotionGate.startRefused(request)
            throw error
        }
        return request
    }

    override fun stopService() {
        if (!promotionGate.stopNowOrWhenPromoted()) return
        val intent = Intent(context, RecordingForegroundService::class.java)
        context.stopService(intent)
    }
}
