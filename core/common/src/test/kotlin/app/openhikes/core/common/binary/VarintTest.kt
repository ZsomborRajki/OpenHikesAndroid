package app.openhikes.core.common.binary

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.ByteArrayOutputStream
import org.junit.Test

class VarintTest {
    @Test
    fun writesSevenBitsAByteLowestFirst() {
        assertThat(hex(0L)).isEqualTo("00")
        assertThat(hex(1L)).isEqualTo("01")
        assertThat(hex(127L)).isEqualTo("7f")
        assertThat(hex(128L)).isEqualTo("8001")
        assertThat(hex(300L)).isEqualTo("ac02")
        assertThat(hex(16_383L)).isEqualTo("ff7f")
        assertThat(hex(16_384L)).isEqualTo("808001")
    }

    /** The top bit is part of the value, not a sign: a 64-bit tile ID or tag takes all ten bytes. */
    @Test
    fun writesAllSixtyFourBitsUnsigned() {
        assertThat(hex(Long.MAX_VALUE)).isEqualTo("ffffffffffffffff7f")
        assertThat(hex(Long.MIN_VALUE)).isEqualTo("80808080808080808001")
        assertThat(hex(-1L)).isEqualTo("ffffffffffffffffff01")

        val unsigned = ByteArrayOutputStream().apply { writeVarint(ULong.MAX_VALUE) }.toByteArray()
        assertThat(unsigned.toHexString()).isEqualTo(hex(-1L))
    }

    @Test
    fun appendsAfterWhatIsAlreadyWritten() {
        val out = ByteArrayOutputStream()
        out.writeVarint(300L)
        out.writeVarint(1UL)

        assertThat(out.toByteArray().toHexString()).isEqualTo("ac0201")
    }

    @Test
    fun zigZagPutsTheSignInTheLowestBit() {
        val expected = mapOf(0 to 0, -1 to 1, 1 to 2, -2 to 3, 2 to 4, Int.MAX_VALUE to -2, Int.MIN_VALUE to -1)
        for ((value, encoded) in expected) {
            assertWithMessage("$value").that(zigZag(value)).isEqualTo(encoded)
        }

        assertThat(zigZag(-1L)).isEqualTo(1L)
        assertThat(zigZag(3_000_000_000L)).isEqualTo(6_000_000_000L)
        assertThat(zigZag(Long.MAX_VALUE)).isEqualTo(-2L)
        assertThat(zigZag(Long.MIN_VALUE)).isEqualTo(-1L)
    }

    private fun hex(value: Long): String {
        val out = ByteArrayOutputStream()
        out.writeVarint(value)
        return out.toByteArray().toHexString()
    }
}
