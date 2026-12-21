package app.openhikes.core.testing.recomposition

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecompositionTraceRowTest {
    @Test
    fun aRowReadsBackAsItWasWritten() {
        val row = traceRow(SHELL, RecompositionKind.INVALIDATED, runs = 4, cause = "State<TrailWalkSessionState>")

        assertThat(RecompositionTraceRow.decode(row.encode())).isEqualTo(row)
    }

    @Test
    fun theArgumentsThatDifferReadBackAsTheyWereWritten() {
        val row = traceRow(ROW, RecompositionKind.PARENT, cause = "under $SHELL", arguments = "2, 4")

        assertThat(RecompositionTraceRow.decode(row.encode())?.arguments).isEqualTo("2, 4")
    }

    @Test
    fun aTabOrLineBreakInATextFieldCannotSplitTheRow() {
        val row = traceRow(SHELL, RecompositionKind.PARENT, cause = "under\ta\nb")

        assertThat(row.encode().lines()).hasSize(1)
        assertThat(RecompositionTraceRow.decode(row.encode())?.cause).isEqualTo("under a b")
    }

    @Test
    fun aLineAKilledJvmLeftHalfWrittenIsNotARow() {
        val line = traceRow(SHELL).encode()

        assertThat(RecompositionTraceRow.decode(line.substringBeforeLast('\t'))).isNull()
        assertThat(RecompositionTraceRow.decode(line.replace("\tcomposed\t", "\tcompos\t"))).isNull()
        assertThat(RecompositionTraceRow.decode("")).isNull()
    }
}
