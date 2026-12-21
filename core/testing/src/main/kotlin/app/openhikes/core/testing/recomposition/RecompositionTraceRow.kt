package app.openhikes.core.testing.recomposition

/** Why a composable ran, as far as the Compose runtime says. */
enum class RecompositionKind(val code: String) {
    /** It was not on screen before: a launch, a pushed screen, a row scrolled in. */
    COMPOSED("composed"),

    /** State it reads itself changed. */
    INVALIDATED("invalidated"),

    /** A composable around it ran again and handed it something it could not skip on. */
    PARENT("parent"),

    /** Nothing was watching the composition it ran in, so there is only the count. */
    UNOBSERVED("unobserved");

    companion object {
        fun ofCode(code: String): RecompositionKind = entries.first { it.code == code }
    }
}

/**
 * What one composable did in one step of one test, for one reason: a line of the raw trace a test
 * JVM writes and the report reads.
 *
 * @property moduleDirectory the Gradle project the test ran in, which is where its sources are.
 * @property testRun the test's position among those its JVM ran, telling apart two runs of one
 * method (a parameterized test).
 * @property stepMethod the method of the test class the step's line is in, empty for composition
 * that no test method was on the stack of.
 * @property runs how many times the composable ran.
 * @property instances how many places on screen those runs were spread over.
 * @property hottest the most runs any one of those places had.
 * @property arguments for a composable its parent ran again, which of its arguments differed:
 * their positions, [RecompositionTrace.NO_ARGUMENT], or empty when that is not known.
 * @property hottestForComposable the most recompositions in one place in the step, across reasons.
 */
data class RecompositionTraceRow(
    val moduleDirectory: String,
    val testClass: String,
    val testMethod: String,
    val testRun: Int,
    val stepIndex: Int,
    val stepMethod: String,
    val fileName: String,
    val line: Int,
    val composable: String,
    val kind: RecompositionKind,
    val cause: String,
    val runs: Int,
    val instances: Int,
    val hottest: Int,
    val arguments: String = "",
    val hottestForComposable: Int = hottest
) {
    fun encode(): String = listOf(
        moduleDirectory, testClass, testMethod, testRun, stepIndex, stepMethod, fileName, line,
        composable, kind.code, cause, runs, instances, hottest, arguments, hottestForComposable
    ).joinToString(SEPARATOR) { it.toString().replace(unsafe, " ") }

    companion object {
        private const val SEPARATOR = "\t"
        private const val FIELDS = 16
        private const val LEGACY_FIELDS = 14
        private val unsafe = Regex("[\\t\\r\\n]")

        /** Null for a line that is not a row, such as one a killed JVM left half written. */
        @Suppress("MagicNumber")
        fun decode(line: String): RecompositionTraceRow? {
            val fields = line.split(SEPARATOR)
            if (fields.size != FIELDS && fields.size != LEGACY_FIELDS) return null
            return runCatching {
                val hottest = fields[13].toInt()
                RecompositionTraceRow(
                    moduleDirectory = fields[0],
                    testClass = fields[1],
                    testMethod = fields[2],
                    testRun = fields[3].toInt(),
                    stepIndex = fields[4].toInt(),
                    stepMethod = fields[5],
                    fileName = fields[6],
                    line = fields[7].toInt(),
                    composable = fields[8],
                    kind = RecompositionKind.ofCode(fields[9]),
                    cause = fields[10],
                    runs = fields[11].toInt(),
                    instances = fields[12].toInt(),
                    hottest = hottest,
                    arguments = fields.getOrNull(14).orEmpty(),
                    hottestForComposable = fields.getOrNull(15)?.toInt() ?: hottest
                )
            }.getOrNull()
        }
    }
}
