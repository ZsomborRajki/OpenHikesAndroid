package app.openhikes.core.testing.android.recomposition

import app.openhikes.core.testing.recomposition.RecompositionTrace

private const val BITS_PER_ARGUMENT = 3
private const val ARGUMENTS_PER_WORD = 10
private const val FORCED_BIT = 1
private const val STATE_MASK = 0b011
private const val DIFFERENT = 0b010

/** What the compiler passes for a composable whose arguments it does not track. */
private const val NOT_TRACKED = -1

/**
 * Which arguments of a composable's call differ from those of its last run, counted from 1 in the
 * order they are declared (an extension receiver comes first): `2, 4`, or
 * [RecompositionTrace.NO_ARGUMENT] when all are as they were. Empty when the compiler does not say.
 *
 * It is what the body compared to decide it could not be skipped. The compiler keeps three bits
 * for each argument, after one that forces the run, and hands the tracer the first two words of
 * them, so arguments past the twentieth are not seen. An argument of a type the compiler holds to
 * be unstable (a class with a `var`, one from a module built without the Compose compiler, a
 * lambda) compares by identity, so an equal object built anew differs. A list compares by equality.
 */
internal fun differingArguments(dirty1: Int, dirty2: Int): String {
    if (dirty1 == NOT_TRACKED) return ""
    val differing = differingIn(dirty1, first = 1) +
        if (dirty2 == NOT_TRACKED) emptyList() else differingIn(dirty2, first = 1 + ARGUMENTS_PER_WORD)
    return differing.joinToString(", ").ifEmpty { RecompositionTrace.NO_ARGUMENT }
}

private fun differingIn(word: Int, first: Int): List<Int> = (0 until ARGUMENTS_PER_WORD)
    .filter { (word shr (FORCED_BIT + it * BITS_PER_ARGUMENT)) and STATE_MASK == DIFFERENT }
    .map { first + it }
