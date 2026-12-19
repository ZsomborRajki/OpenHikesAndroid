package app.openhikes.core.location

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Seam decoupling recording engine lifecycle from [RecordingForegroundService] intent dispatch.
 */
interface RecordingServiceBridge {
    fun ensureStarted()

    fun stopService()
}

/**
 * Keeps a stop from overtaking a `startForegroundService` request that [RecordingForegroundService]
 * has not answered with `startForeground` yet: Android crashes the app when a service started that
 * way is stopped before it promotes itself, which a location registration refused right after the
 * start request would otherwise do. A stop asked for while a start is pending is held, and the
 * service stops itself as soon as it has promoted; a newer start request withdraws the held stop.
 */
@Singleton
class RecordingServicePromotionGate @Inject constructor() {
    private val lock = Any()
    private var awaitingPromotion = false
    private var stopWhenPromoted = false

    /** Records a start request; answers whether an earlier one was still pending. */
    fun startRequested(): Boolean = synchronized(lock) {
        val wasAwaiting = awaitingPromotion
        awaitingPromotion = true
        stopWhenPromoted = false
        wasAwaiting
    }

    /** The start request the platform refused; an earlier pending one still stands. */
    fun startRefused(earlierStillPending: Boolean) = synchronized(lock) {
        awaitingPromotion = earlierStillPending
    }

    /** Whether the service may be stopped now; when not, the stop is held until it promotes. */
    fun stopNowOrWhenPromoted(): Boolean = synchronized(lock) {
        if (awaitingPromotion) stopWhenPromoted = true
        !awaitingPromotion
    }

    /** Called once the service has promoted itself; answers whether a held stop is due. */
    fun promoted(): Boolean = synchronized(lock) {
        val stopDue = stopWhenPromoted
        awaitingPromotion = false
        stopWhenPromoted = false
        stopDue
    }
}

@Singleton
internal class AndroidRecordingServiceBridge @Inject constructor(
    @ApplicationContext private val context: Context,
    private val promotionGate: RecordingServicePromotionGate
) : RecordingServiceBridge {
    override fun ensureStarted() {
        val intent = Intent(context, RecordingForegroundService::class.java).apply {
            action = RecordingForegroundService.ACTION_START
        }
        val earlierStillPending = promotionGate.startRequested()
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (error: IllegalStateException) {
            promotionGate.startRefused(earlierStillPending)
            throw error
        } catch (error: SecurityException) {
            promotionGate.startRefused(earlierStillPending)
            throw error
        }
    }

    override fun stopService() {
        if (!promotionGate.stopNowOrWhenPromoted()) return
        val intent = Intent(context, RecordingForegroundService::class.java)
        context.stopService(intent)
    }
}
