package app.openhikes.core.testing.android.recomposition

import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.CompositionObserverHandle
import androidx.compose.runtime.tooling.ObservableComposition
import com.google.common.truth.Truth.assertThat
import org.junit.Test

@OptIn(ExperimentalComposeRuntimeApi::class)
class CompositionWatchTest {
    private class FakeScope : RecomposeScope {
        override fun invalidate() = Unit
    }

    private class RecordingSink : ScopeSink {
        val entered = ArrayList<Pair<Any, String?>>()
        val exited = ArrayList<Any>()
        val disposed = ArrayList<Any>()

        override fun scopeEntered(scope: Any, cause: String?) {
            entered += scope to cause
        }

        override fun scopeExited(scope: Any) {
            exited += scope
        }

        override fun scopeDisposed(scope: Any) {
            disposed += scope
        }
    }

    private val composition = object : ObservableComposition {
        override fun setObserver(observer: CompositionObserver) = object : CompositionObserverHandle {
            override fun dispose() = Unit
        }
    }
    private val sink = RecordingSink()
    private val watch = CompositionWatch(sink)
    private val scope = FakeScope()

    @Test
    fun anInvalidationIsTheCauseOfItsScopesNextRun() {
        watch.onScopeInvalidated(scope, null)

        pass { watch.onScopeEnter(scope) }

        assertThat(sink.entered).containsExactly(scope to "invalidate()")
    }

    @Test
    fun aScopeNothingInvalidatedHasNoCause() {
        pass { watch.onScopeEnter(scope) }

        assertThat(sink.entered).containsExactly(scope to null)
    }

    @Test
    fun severalInvalidationsOfOneScopeAreNamedOnceEachInOrder() {
        watch.onScopeInvalidated(scope, null)
        watch.onScopeInvalidated(scope, "text")
        watch.onScopeInvalidated(scope, null)

        pass { watch.onScopeEnter(scope) }

        assertThat(sink.entered).containsExactly(scope to "String, invalidate()")
    }

    @Test
    fun aCauseIsUsedOnce() {
        watch.onScopeInvalidated(scope, null)
        pass { watch.onScopeEnter(scope) }

        pass { watch.onScopeEnter(scope) }

        assertThat(sink.entered.last()).isEqualTo(scope to null)
    }

    @Test
    fun anInvalidationThePassNeverActedOnIsNotBlamedForALaterRun() {
        watch.onScopeInvalidated(scope, null)
        pass { }

        pass { watch.onScopeEnter(scope) }

        assertThat(sink.entered).containsExactly(scope to null)
    }

    @Test
    fun anInvalidationThatArrivesDuringAPassIsKeptForTheNext() {
        pass { watch.onScopeInvalidated(scope, null) }

        pass { watch.onScopeEnter(scope) }

        assertThat(sink.entered).containsExactly(scope to "invalidate()")
    }

    @Test
    fun leavingAndDisposingAScopeReachTheSink() {
        val other = FakeScope()
        watch.onScopeInvalidated(other, null)

        watch.onScopeExit(scope)
        watch.onScopeDisposed(other)
        pass { watch.onScopeEnter(other) }

        assertThat(sink.exited).containsExactly(scope)
        assertThat(sink.disposed).containsExactly(other)
        assertThat(sink.entered).containsExactly(other to null)
    }

    private fun pass(compose: () -> Unit) {
        watch.onBeginComposition(composition)
        compose()
        watch.onEndComposition(composition)
    }
}
