package app.openhikes.core.location

import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Seam decoupling recording engine lifecycle from [RecordingForegroundService] intent dispatch. Only
 * [OutingOwner] calls it: each engine has a handle of its own there, so that neither stops the
 * service the other needs.
 */
interface RecordingServiceBridge {
    /**
     * Asks for the service and returns once it runs in the foreground. Android refuses it in two
     * places, the request itself and the `startForeground` the service answers it with, and either
     * refusal is thrown here as Android threw it: an [IllegalStateException] or a [SecurityException].
     *
     * A caller cancelled meanwhile hears the answer all the same, so that it can still put right
     * what it began. The wait always ends: a start Android accepted is delivered to the service, in
     * this very process, and the service answers it there; should the service never get to it,
     * Android ends the app, and the wait with it.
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
 * asked for at once, by a recording and by a trail, one in the background and one from the screen,
 * and from two threads, so they may reach Android in another order than they were noted down here.
 * Each start therefore carries an ID in its intent, and the service answers that one alone: what
 * Android refuses the one it may allow the other. A start without an ID, or with one already
 * answered or from an earlier process, answers nobody, and nobody waits for it.
 *
 * The service being destroyed is no answer either: an instance on its way out can go after the start
 * that brings up the next one was noted down.
 */
@Singleton
class RecordingServicePromotionGate @Inject constructor() {
    private val lock = Any()
    private val pending = mutableMapOf<String, CompletableDeferred<RuntimeException?>>()
    private var stopWhenPromoted = false

    /**
     * Records a start request, before Android is asked; returns what completes with the service's
     * answer to it, `null` once it promoted. No two requests may share a [requestId].
     */
    fun startRequested(requestId: String): CompletableDeferred<RuntimeException?> = synchronized(lock) {
        stopWhenPromoted = false
        CompletableDeferred<RuntimeException?>().also { pending[requestId] = it }
    }

    /**
     * The platform refused the request itself, so the service will not answer it; others still stand.
     * Answers whether a stop held for it is due.
     */
    fun startRefused(requestId: String): Boolean = settle(requestId, null)

    /** Whether the service may be stopped now; when not, the stop is held until every start is answered. */
    fun stopNowOrWhenPromoted(): Boolean = synchronized(lock) {
        if (pending.isNotEmpty()) stopWhenPromoted = true
        pending.isEmpty()
    }

    /** Called once the service has promoted itself for [requestId]; answers whether a held stop is due. */
    fun promoted(requestId: String?): Boolean = settle(requestId, null)

    /**
     * Called when Android refused the promotion for [requestId] with [refusal]. The service stops
     * itself then, so a held stop is done with, unless another start is still pending.
     */
    fun refused(requestId: String?, refusal: RuntimeException) {
        settle(requestId, refusal)
    }

    private fun settle(requestId: String?, answer: RuntimeException?): Boolean {
        val answered: CompletableDeferred<RuntimeException?>?
        val stopDue: Boolean
        synchronized(lock) {
            answered = pending.remove(requestId)
            stopDue = stopWhenPromoted && pending.isEmpty()
            if (stopDue) stopWhenPromoted = false
        }
        answered?.complete(answer)
        return stopDue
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
        val requestId = UUID.randomUUID().toString()
        val intent = Intent(context, RecordingForegroundService::class.java).apply {
            action = RecordingForegroundService.ACTION_START
            putExtra(RecordingForegroundService.EXTRA_START_REQUEST_ID, requestId)
        }
        val request = promotionGate.startRequested(requestId)
        try {
            // Android can also turn a start down without throwing, for an app it restricts: no
            // service comes then, and none would answer.
            checkNotNull(context.startForegroundService(intent)) { "Android did not start the location service" }
        } catch (error: IllegalStateException) {
            startRefused(requestId)
            throw error
        } catch (error: SecurityException) {
            startRefused(requestId)
            throw error
        }
        return request
    }

    private fun startRefused(requestId: String) {
        if (promotionGate.startRefused(requestId)) stopStartedService()
    }

    override fun stopService() {
        if (promotionGate.stopNowOrWhenPromoted()) stopStartedService()
    }

    private fun stopStartedService() {
        context.stopService(Intent(context, RecordingForegroundService::class.java))
    }
}
