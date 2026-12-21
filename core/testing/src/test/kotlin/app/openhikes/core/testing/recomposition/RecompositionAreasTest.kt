package app.openhikes.core.testing.recomposition

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecompositionAreasTest {
    private val trace = RecompositionTrace.of(
        listOf(
            traceRow(SHELL, RecompositionKind.COMPOSED, step = 1),
            traceRow(SHELL, RecompositionKind.INVALIDATED, runs = 2, cause = "State<MapChromeUiState>", step = 2),
            traceRow(SHELL, RecompositionKind.INVALIDATED, runs = 3, cause = "State<Boolean>", step = 3),
            traceRow(ROW, RecompositionKind.PARENT, runs = 8, hottest = 2, cause = "under $SHELL", step = 2),
            traceRow(
                ROW,
                RecompositionKind.PARENT,
                runs = 4,
                hottest = 1,
                cause = "under $SHELL",
                step = 3,
                arguments = "2"
            ),
            traceRow(STATS, RecompositionKind.INVALIDATED, cause = "State<RecordingStats>", step = 2),
            traceRow(ROW, RecompositionKind.PARENT, runs = 1, cause = "under $STATS", testMethod = "walkEnds")
        ),
        TestStatements { _, _, _ -> null }
    )
    private val areas = RecompositionAreas.of(trace).associateBy { it.name }

    @Test
    fun aComposableBelongsToItsFeatureItsSharedModuleOrTheShell() {
        assertThat(RecompositionAreas.areaOf(STATS)).isEqualTo("feature.recording")
        assertThat(RecompositionAreas.areaOf(ROW)).isEqualTo("core.ui")
        assertThat(RecompositionAreas.areaOf(SHELL)).isEqualTo("shell")
        assertThat(RecompositionAreas.areaOf("app.openhikes.shell.OpenHikesApp.<anonymous> (OpenHikesApp.kt:190)"))
            .isEqualTo("shell")
        assertThat(RecompositionAreas.areaOf("app.openhikes.MainActivity.onCreate.<anonymous> (MainActivity.kt:60)"))
            .isEqualTo("app")
        assertThat(RecompositionAreas.areaOf("app.openhikes.rememberLinks.<anonymous> (Links.kt:9)")).isEqualTo("app")
    }

    @Test
    fun aStartSumsItsOwnRunsAndWhatItDraggedAlongOverEveryStep() {
        val start = areas.getValue("shell").starts.single()

        assertThat(start.composable).isEqualTo(SHELL)
        assertThat(start.states).containsExactly("State<Boolean>", "State<MapChromeUiState>").inOrder()
        assertThat(start.runs).isEqualTo(5)
        assertThat(start.steps).isEqualTo(2)
        assertThat(start.dragged).isEqualTo(12)
        assertThat(start.step.index).isEqualTo(2)
    }

    @Test
    fun aComposableOnlyDraggedAlongStartsNothing() {
        assertThat(areas.getValue("core.ui").starts).isEmpty()
    }

    @Test
    fun whatIsDraggedAlongIsToldApartByWhatStartedItAndTheArgumentsThatDiffer() {
        val rows = areas.getValue("core.ui").dragged

        assertThat(rows.map { Triple(it.startedBy, it.arguments, it.runs) }).containsExactly(
            Triple(SHELL, "", 8),
            Triple(SHELL, "2", 4),
            Triple(STATS, "", 1)
        ).inOrder()
        assertThat(rows.first().hottest).isEqualTo(2)
    }

    @Test
    fun aSharedRowIsAlsoInTheReportOfTheScreenThatRanItAgain() {
        assertThat(areas.getValue("shell").dragged.map { it.composable to it.runs })
            .containsExactly(ROW to 8, ROW to 4).inOrder()
        assertThat(areas.getValue("feature.recording").dragged.single().startedBy).isEqualTo(STATS)
    }

    @Test
    fun whatALibraryComposableStartedIsOnlyInTheAreaItRanIn() {
        val surface = "androidx.compose.material3.Surface (Surface.kt:100)"
        val underALibrary = RecompositionTrace.of(
            listOf(traceRow(ROW, RecompositionKind.PARENT, cause = "under $surface")),
            TestStatements { _, _, _ -> null }
        )

        assertThat(RecompositionAreas.of(underALibrary).map { it.name }).containsExactly("core.ui")
    }

    @Test
    fun whatATestComposesItselfIsLeftOut() {
        val content = "app.openhikes.shell.MapTipOverlayTest.setContent.<anonymous> (MapTipOverlayTest.kt:80)"
        val fakeMap = "app.openhikes.core.testing.android.FakeTrailMapRenderer.Render (FakeTrailMapRenderer.kt:386)"
        val underATest = RecompositionTrace.of(
            listOf(
                traceRow(content, RecompositionKind.INVALIDATED, cause = "State<Boolean>"),
                traceRow(ROW, RecompositionKind.PARENT, cause = "under $content"),
                traceRow(fakeMap, RecompositionKind.PARENT, cause = "under $SHELL"),
                traceRow(STATS, RecompositionKind.INVALIDATED, cause = "State<Int>")
            ),
            TestStatements { _, _, _ -> null }
        )

        assertThat(RecompositionAreas.of(underATest).map { it.name }).containsExactly("feature.recording")
    }

    @Test
    fun aTraceThatOnlyComposedNewContentHasNoAreas() {
        val launch = RecompositionTrace.of(listOf(traceRow(SHELL)), TestStatements { _, _, _ -> null })

        assertThat(RecompositionAreas.of(launch)).isEmpty()
    }
}
