package app.openhikes.core.testing.recomposition

/** A raw trace row for the report's tests, with only what a test cares about spelled out. */
@Suppress("LongParameterList")
internal fun traceRow(
    composable: String,
    kind: RecompositionKind = RecompositionKind.COMPOSED,
    runs: Int = 1,
    cause: String = "",
    hottest: Int = runs,
    step: Int = 1,
    line: Int = 40 + step,
    testMethod: String = "fixesMoveTheFigure",
    testClass: String = "app.openhikes.WalkJourneyTest",
    testRun: Int = 1,
    stepMethod: String = testMethod,
    fileName: String = "app/openhikes/WalkJourneyTest.kt",
    arguments: String = ""
) = RecompositionTraceRow(
    moduleDirectory = "/repo/app",
    testClass = testClass,
    testMethod = testMethod,
    testRun = testRun,
    stepIndex = step,
    stepMethod = stepMethod,
    fileName = fileName,
    line = line,
    composable = composable,
    kind = kind,
    cause = cause,
    runs = runs,
    instances = 1,
    hottest = hottest,
    arguments = arguments
)

internal const val SHELL = "app.openhikes.shell.OpenHikesApp (OpenHikesApp.kt:185)"
internal const val STATS = "app.openhikes.feature.recording.RecordingStats (RecordingStats.kt:40)"
internal const val ROW = "app.openhikes.core.ui.components.HikeRow (HikeRow.kt:60)"
