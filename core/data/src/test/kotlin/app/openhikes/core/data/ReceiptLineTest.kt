package app.openhikes.core.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

internal class ReceiptLineTest {
    @Test
    fun marksAreReadAndWrittenBackUnchanged() {
        val history = "t:o:deleted:v\nrecovered:r\nrecovered:restored:s\nrestored:r\nreceipt\n\nback:t,r"
        val lines = ReceiptLine.read(history)

        assertThat(ReceiptLine.write(lines)).isEqualTo(history)
        assertThat(lines.map { it.receipt != null }.indexOf(true)).isEqualTo(0)
        assertThat(lines.filter { it.isRecovered }).containsExactly(lines[1], lines[2])
        assertThat(lines.filter { it.isRestoredAfterRecovery }).containsExactly(lines[2])
        assertThat(lines.filter { it.isRestored }).containsExactly(lines[3])
        assertThat(lines.filter { it.isPutBack }).containsExactly(lines[6])
        assertThat(lines.last().revisionsBefore).containsExactly("t", "r")
        assertThat(lines.filter { it.isRecoveryOf("r") }).containsExactly(lines[1])
        assertThat(ReceiptLine.latestToken(history)).isEqualTo("t")
        assertThat(ReceiptLine.read(null)).isEmpty()
    }

    @Test
    fun aReceiptWithoutItsAccountIsDamaged() {
        val damaged = listOf("t%w=1", "t~d+l@w=1^f", "t%w=1:x")
        val others = listOf("", "receipt", "recovered:r", "back:t,r", "t:o:deleted", "t:o:live2-c|w=1:v.a!s&r#k%w=2~d+l@w=2")
        assertThat((damaged + others).filter { ReceiptLine(it).isDamaged }).isEqualTo(damaged)
    }

    @Test
    fun marksOfAnImportAreWritten() {
        assertThat(ReceiptLine.recovered("r").text).isEqualTo("recovered:r")
        assertThat(ReceiptLine.restored("r").text).isEqualTo("restored:r")
        assertThat(ReceiptLine.restoredAfterRecovery("r").text).isEqualTo("recovered:restored:r")
        assertThat(ReceiptLine("t:o:retained-c:v~d^f").withoutRetained().text).isEqualTo("t:o:deleted:v~d^f")
    }

    @Test
    fun aHikePutBackNamesTheRevisionsOfReceiptsThatHadIt() {
        fun putBack(vararg receipts: String) = ReceiptLine.putBack(receipts.map(::ReceiptLine))?.text

        assertThat(putBack("t:o:live2-c|w=1:v.a!s&r#k%w=2~d^f", "q:o:pending:v!s%w=1", "t:p:live-c:v", "x:o:deleted:v"))
            .isEqualTo("back:t,r,q")
        assertThat(putBack("x:o:deleted:v", "y:o:retained-c:v", "recovered:r")).isNull()
    }
}
