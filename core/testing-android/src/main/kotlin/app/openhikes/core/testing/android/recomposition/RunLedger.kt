package app.openhikes.core.testing.android.recomposition

import app.openhikes.core.testing.recomposition.RecompositionKind
import app.openhikes.core.testing.recomposition.RecompositionTrace
import java.util.IdentityHashMap

/** One composable body that ran, and once its scope is left, why. */
internal class ComposableRun(val name: String, val parent: ComposableRun?, val dirty1: Int, val dirty2: Int) {
    /** The restart scope this body belongs to. A composable that returns a value has none. */
    var scope: Any? = null
    var kind: RecompositionKind? = null
    var cause: String = ""

    /** The body that ended before this one at the same depth, since a scope was last entered there. */
    var endedBefore: ComposableRun? = null

    /** The body this ran for as a default argument, which is then what it ran inside of. */
    var defaultArgumentOf: ComposableRun? = null

    val enclosing: ComposableRun? get() = defaultArgumentOf ?: parent
}

/**
 * How often one composable ran in a step for one reason.
 *
 * @property arguments which of its arguments differed, for one its parent handed new ones.
 * @property hottestForComposable the most recompositions in one place across all reasons in the step.
 */
internal data class RunTally(
    val composable: String,
    val kind: RecompositionKind,
    val cause: String,
    val runs: Int,
    val instances: Int,
    val hottest: Int,
    val arguments: String = "",
    val hottestForComposable: Int = hottest
)

/**
 * Pairs the two things the runtime reports separately: the markers that name each composable body
 * that runs ([ComposableTraceHub]) and the restart scopes it enters and leaves ([CompositionWatch]),
 * which say whether the scope is new and what invalidated it.
 *
 * A restartable composable enters its scope, runs its body between a start and an end marker
 * unless it is skipped, and leaves the scope straight after the end marker. So the body of a scope
 * is the last one to have ended at the depth the scope was entered at, when the scope is left.
 * Pairing on the way out rather than the way in matters: a default argument that calls a
 * composable (`colors = ButtonDefaults.colors()`) runs between the scope's entry and its own start
 * marker, and is counted as running inside that body.
 *
 * A scope can be left with a body at its depth that is not its own. When a composable is skipped,
 * the runtime recomposes what was invalidated inside it before leaving its scope, and a body that
 * has no markers of its own (none in this app) would show its last child there. A body that has
 * its scope already therefore keeps it. Before that check, half of the content lambdas a parent
 * had rebuilt read as dragged along by the composable that skipped.
 *
 * Only composables under [packagePrefix] are kept, but every body is followed, because the reason
 * an app composable ran is often a library one around it.
 */
internal class RunLedger(private val packagePrefix: String, private val onPassStart: () -> Unit) :
    ComposableTraceHub.Listener,
    ScopeSink {
    private class EnteredScope(val scope: Any, val depth: Int, val cause: String?, val firstSeen: Boolean)

    private class Stacks {
        val open = ArrayList<ComposableRun>()
        val lastEndedAtDepth = ArrayList<ComposableRun?>()
        val entered = ArrayList<EnteredScope>()

        fun lastEndedAt(depth: Int): ComposableRun? = lastEndedAtDepth.getOrNull(depth)

        fun setLastEndedAt(depth: Int, run: ComposableRun?) {
            while (lastEndedAtDepth.size <= depth) lastEndedAtDepth += null
            lastEndedAtDepth[depth] = run
        }
    }

    private val lock = Any()
    private val stacks = ThreadLocal<Stacks>()
    private val knownScopes = IdentityHashMap<Any, Unit>()
    private val kept = ArrayList<ComposableRun>()

    override fun composableStarted(name: String, dirty1: Int, dirty2: Int) {
        val stack = threadStacks()
        if (stack.open.isEmpty()) onPassStart()
        val run = ComposableRun(name, stack.open.lastOrNull(), dirty1, dirty2)
        stack.open += run
        if (name.startsWith(packagePrefix)) synchronized(lock) { kept += run }
    }

    override fun composableEnded() {
        val stack = threadStacks()
        if (stack.open.isEmpty()) return
        val run = stack.open.removeAt(stack.open.lastIndex)
        val depth = stack.open.size
        run.endedBefore = stack.lastEndedAt(depth)
        stack.setLastEndedAt(depth, run)
    }

    override fun scopeEntered(scope: Any, cause: String?) {
        val stack = threadStacks()
        val firstSeen = synchronized(lock) { knownScopes.put(scope, Unit) == null }
        val depth = stack.open.size
        // Whatever ended here before belongs to an earlier scope, not to this one.
        stack.setLastEndedAt(depth, null)
        stack.entered += EnteredScope(scope, depth, cause, firstSeen)
    }

    override fun scopeExited(scope: Any) {
        val stack = threadStacks()
        val index = stack.entered.indexOfLast { it.scope === scope }
        if (index < 0) return
        val entered = stack.entered[index]
        while (stack.entered.size > index) stack.entered.removeAt(stack.entered.lastIndex)
        // Nothing ended at this depth since the scope was entered: the composable was skipped. And
        // a body that has another scope already is one the runtime recomposed inside a composable
        // it skipped, before leaving that composable's scope: it is not that composable's body.
        val body = stack.lastEndedAt(entered.depth)?.takeIf { it.scope == null || it.scope === scope }
        body?.bind(entered)
    }

    private fun ComposableRun.bind(entered: EnteredScope) {
        scope = entered.scope
        cause = entered.cause.orEmpty()
        kind = when {
            entered.cause != null -> RecompositionKind.INVALIDATED
            entered.firstSeen -> RecompositionKind.COMPOSED
            else -> RecompositionKind.PARENT
        }
        // What ran here before the body with no scope of its own is one of its default arguments.
        var default = endedBefore
        endedBefore = null
        while (default != null && default.scope == null) {
            val earlier = default.endedBefore
            default.endedBefore = null
            default.defaultArgumentOf = this
            default = earlier
        }
    }

    override fun scopeDisposed(scope: Any) {
        synchronized(lock) { knownScopes.remove(scope) }
    }

    private fun threadStacks(): Stacks = stacks.get() ?: Stacks().also(stacks::set)

    /** Takes the composables kept since the last call, counted by name and reason. */
    fun drain(): List<RunTally> {
        val runs = synchronized(lock) { kept.toList().also { kept.clear() } }
        return tally(runs)
    }

    /** Forgets every scope: the compositions of the test before are gone. */
    fun reset() {
        synchronized(lock) {
            kept.clear()
            knownScopes.clear()
        }
        stacks.remove()
    }
}

private class Reason(val kind: RecompositionKind, val cause: String, val instance: Any?, val arguments: String = "")

private data class TallyKey(
    val composable: String,
    val kind: RecompositionKind,
    val cause: String,
    val arguments: String
)

private class Count {
    var runs = 0
    val perInstance = IdentityHashMap<Any, Int>()
}

private fun tally(runs: List<ComposableRun>): List<RunTally> {
    val counts = LinkedHashMap<TallyKey, Count>()
    val recompositions = HashMap<String, IdentityHashMap<Any, Int>>()
    for (run in runs) {
        val reason = run.reason()
        val count = counts.getOrPut(TallyKey(run.name, reason.kind, reason.cause, reason.arguments), ::Count)
        count.runs++
        reason.instance?.let {
            count.perInstance.merge(it, 1, Int::plus)
            if (reason.kind != RecompositionKind.COMPOSED) {
                recompositions.getOrPut(run.name, ::IdentityHashMap).merge(it, 1, Int::plus)
            }
        }
    }
    val hottest = recompositions.mapValues { (_, instances) -> instances.values.max() }
    return counts.map { (key, count) ->
        RunTally(
            composable = key.composable,
            kind = key.kind,
            cause = key.cause,
            runs = count.runs,
            instances = count.perInstance.size,
            hottest = count.perInstance.values.maxOrNull() ?: 0,
            arguments = key.arguments,
            hottestForComposable = hottest[key.composable] ?: count.perInstance.values.maxOrNull() ?: 0
        )
    }
}

/**
 * Why this body ran. One with no scope of its own (a `remember…()` that returns a value, an inline
 * lambda) ran because the scope around it did, and counts as an instance of that scope. A scope
 * invalidated only by hand is a content lambda its parent rebuilt, so it names what started that.
 */
private fun ComposableRun.reason(): Reason {
    var owner: ComposableRun? = this
    while (owner != null && owner.kind == null) owner = owner.enclosing
    val ownerKind = owner?.kind ?: return Reason(RecompositionKind.UNOBSERVED, "", null)
    return when {
        owner === this && isRebuilt() -> Reason(ownerKind, "$BY_HAND ${startedAbove(enclosing)}".trim(), scope)
        owner === this && ownerKind != RecompositionKind.PARENT -> Reason(ownerKind, cause, scope)
        ownerKind == RecompositionKind.COMPOSED -> Reason(RecompositionKind.COMPOSED, "", owner.scope)
        // Only a composable with a scope of its own could have been skipped, so only its arguments matter.
        owner === this -> Reason(
            RecompositionKind.PARENT,
            startedAbove(enclosing),
            scope,
            differingArguments(dirty1, dirty2)
        )
        else -> Reason(RecompositionKind.PARENT, startedAbove(owner), owner.scope)
    }
}

private fun ComposableRun.isRebuilt(): Boolean = kind == RecompositionKind.INVALIDATED && cause == BY_HAND

/**
 * The nearest composable from [start] outwards whose own state changed, as `under <its name>`. A
 * subcomposition (the content of a `BoxWithConstraints`, a lazy item) runs in a pass of its own
 * with nothing around it, and then names the nearest lambda that was rebuilt instead.
 */
private fun startedAbove(start: ComposableRun?): String {
    var rebuilt: ComposableRun? = null
    var run = start
    while (run != null && (run.kind != RecompositionKind.INVALIDATED || run.isRebuilt())) {
        if (rebuilt == null && run.isRebuilt()) rebuilt = run
        run = run.enclosing
    }
    return (run ?: rebuilt)?.let { "under ${it.name}" }.orEmpty()
}

private const val BY_HAND = RecompositionTrace.INVALIDATED_BY_HAND
