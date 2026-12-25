package app.openhikes.feature.hikes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Completed work waiting for the screen that owns it. A ViewModel may outlive several activities,
 * each with its own navigator. Keep only the answers here, including consecutive deletions.
 */
internal class HikeNavigationResults<T : Any> {
    private val waiting = MutableStateFlow<List<T>>(emptyList())
    val pending = waiting.asStateFlow()

    fun publish(result: T) {
        waiting.update { it + result }
    }

    /** Claim once even if two copies of the screen briefly overlap. */
    fun take(): T? {
        val batch = waiting.value
        return batch.firstOrNull()?.takeIf { waiting.compareAndSet(batch, batch.drop(1)) }
    }
}

/** Navigation belongs to the resumed route. Never keep its callbacks in the ViewModel's coroutine. */
@Composable
internal fun <T : Any> NavigateAfterWork(results: HikeNavigationResults<T>, onResult: (T) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentOnResult by rememberUpdatedState(onResult)
    LaunchedEffect(lifecycle, results) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            results.pending.collect { results.take()?.let(currentOnResult) }
        }
    }
}
