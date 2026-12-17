package app.openhikes.core.common.links

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SharedHikeTextTest {
    @Test
    fun aNameCannotReorderTheWordsAroundItOrSpreadOverLines() {
        assertThat(SharedHikeText.line("‮Anna‬")).isEqualTo("Anna")
        assertThat(SharedHikeText.line("An⁦na⁩")).isEqualTo("Anna")
        assertThat(SharedHikeText.line("Anna\n\n\n\nBob\tC D")).isEqualTo("Anna Bob C D")
    }

    @Test
    fun rightToLeftWritingAndJoinedEmojiStayAsTheyAre() {
        assertThat(SharedHikeText.line("שלום עולם")).isEqualTo("שלום עולם")
        assertThat(SharedHikeText.line("‏مرحبا")).isEqualTo("‏مرحبا")
        assertThat(SharedHikeText.line("👩‍👩‍👧 🇭🇺")).isEqualTo("👩‍👩‍👧 🇭🇺")
    }

    @Test
    fun notesKeepTheirLineBreaksButNotTheirOverrides() {
        assertThat(SharedHikeText.paragraphs("Clear water.\r\n‮Swim‬ at noon.\u0007"))
            .isEqualTo("Clear water.\nSwim at noon.")
    }

    @Test
    fun aTextOfNothingVisibleIsNoText() {
        assertThat(SharedHikeText.line("‮‬\n ")).isNull()
        assertThat(SharedHikeText.paragraphs("\n⁦\n")).isNull()
        assertThat(SharedHikeText.line(null)).isNull()
    }
}
