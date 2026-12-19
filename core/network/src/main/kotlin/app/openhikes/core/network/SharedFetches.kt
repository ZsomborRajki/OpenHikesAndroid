package app.openhikes.core.network

import java.util.concurrent.ConcurrentMap
import kotlinx.coroutines.Deferred

/**
 * The fetch in flight for [key], joined if there is one, or else [newLazyFetch]'s, which becomes
 * the one in flight and leaves this map when it completes.
 *
 * [newLazyFetch] must return a fetch created with `CoroutineStart.LAZY` and not yet started. A
 * caller on another thread can put its own fetch for [key] between this caller's look-up and its
 * insert; the atomic `putIfAbsent` makes the later caller join that one and cancel its own before
 * it ever ran, so a key never has two fetches running. That window is a gap between two map
 * operations with no suspension point in it, so no test dispatcher can open it: the tests open it
 * by putting a rival fetch from inside [newLazyFetch], which runs exactly there.
 */
internal fun <K : Any, T> ConcurrentMap<K, Deferred<T>>.joinOrStartSharedFetch(
    key: K,
    newLazyFetch: () -> Deferred<T>
): Deferred<T> = get(key) ?: run {
    val created = newLazyFetch()
    val winner = putIfAbsent(key, created)
    if (winner != null) {
        created.cancel()
        winner
    } else {
        created.invokeOnCompletion { remove(key, created) }
        created.start()
        created
    }
}
