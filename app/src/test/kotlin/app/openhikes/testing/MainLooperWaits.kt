package app.openhikes.testing

import android.os.Looper
import java.util.concurrent.TimeUnit
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPausedLooper

/**
 * Runs the main looper until [condition] holds, and still does once what it let through has run too.
 * At the deadline it fails, naming what was [awaited].
 *
 * For tests without a Compose rule, such as those of services and receivers. Work that ends on
 * another thread comes back through the main looper, which Robolectric runs only when told to. A
 * test with a Compose rule uses `waitUntilMainLooperShows`, which moves the Compose clock as well.
 */
internal fun idleMainLooperUntil(awaited: String, timeoutMillis: Long = WAIT_MILLIS, condition: () -> Boolean) {
    val looper = shadowOf(Looper.getMainLooper()) as ShadowPausedLooper
    val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    while (!looper.holdsAcrossAnIdle(condition)) {
        if (System.nanoTime() >= deadlineNanos) {
            throw AssertionError("Waited $timeoutMillis ms in vain for $awaited")
        }
        // Returns as soon as something is posted, and otherwise in time to look again.
        looper.poll(LOOK_AGAIN_MILLIS)
    }
}

private fun ShadowPausedLooper.holdsAcrossAnIdle(condition: () -> Boolean): Boolean {
    idle()
    if (!condition()) return false
    idle()
    return condition()
}

private const val WAIT_MILLIS = 10_000L
private const val LOOK_AGAIN_MILLIS = 10L
