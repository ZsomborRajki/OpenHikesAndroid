package app.openhikes.core.network

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

/**
 * [count] threads for coroutines, on which a test can [hold] the work it watches and learn when all
 * other work is done: how many got as far as [hold] is then known, with no wait to guess at.
 */
internal class HoldingThreads(count: Int) :
    CoroutineDispatcher(),
    AutoCloseable {
    private val pool = Executors.newFixedThreadPool(count)
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var unfinished = 0
    private var held = 0
    private var isReleased = false

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        change { unfinished += 1 }
        pool.execute {
            try {
                block.run()
            } finally {
                change { unfinished -= 1 }
            }
        }
    }

    /** Blocks the calling thread, one of these, until [release]. */
    fun hold() = lock.withLock {
        held += 1
        changed.signalAll()
        while (!isReleased) changed.await()
        held -= 1
    }

    fun release() = change { isReleased = true }

    /** Waits until every piece of work is held, or waits for one that is, and answers how many are held. */
    fun awaitNothingLeftToRun(): Int = lock.withLock {
        var nanosLeft = TimeUnit.SECONDS.toNanos(LONGEST_WAIT_SECONDS)
        while (held == 0 || unfinished > held) {
            check(nanosLeft > 0L) { "$unfinished pieces of work unfinished, $held of them held" }
            nanosLeft = changed.awaitNanos(nanosLeft)
        }
        held
    }

    override fun close() {
        release()
        pool.shutdown()
    }

    private fun change(change: () -> Unit) = lock.withLock {
        change()
        changed.signalAll()
    }

    private companion object {
        const val LONGEST_WAIT_SECONDS = 30L
    }
}
