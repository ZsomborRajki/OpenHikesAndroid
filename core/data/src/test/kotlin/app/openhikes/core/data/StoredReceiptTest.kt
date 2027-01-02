package app.openhikes.core.data

import app.openhikes.core.common.sync.DriveHike
import app.openhikes.core.common.sync.DriveVersion
import app.openhikes.core.common.sync.HikePart
import app.openhikes.core.common.sync.PartVersion
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Phones in use hold these texts. A failure here means that a hike could be deleted or doubled
 * after an update, so a row may be added but never changed.
 */
internal class StoredReceiptTest {
    /** What is stored, and all that it says. A note tells which builds wrote it if not every one. */
    private val stored = listOf(
        "t:o:live2-c|w=1,x=2:v" to "live clock content=c version=v",
        // Development builds before the counters.
        "t:o:live-c:v" to "live legacy content=c version=v",
        "t:o:deleted:v" to "deleted version=v",
        "t:o:retained-c:v" to "deleted retained content=c version=v",

        // A first upload.
        "t:o:pending:v!s%w=1" to "pending version=v first sent=s revision=t counters",
        "t:o:pending:v" to "pending version=v first revision=t",
        // A restore over the deletion p, which then turns out not to be in Drive, and an edit after it.
        "t:o:pending:v.p!s%w=1" to "pending version=v parent=p sent=s revision=t counters",
        "t:o:pending:v.p^f^g!s%w=1" to "pending version=v parent=p[f,g] sent=s revision=t counters",
        "t:o:pending:v.p!s#r|w=1%w=2" to "pending version=v parent=p sent=s revision=t origin=r|w=1 counters",
        "t:o:pending:v.p^!s#r|w=1%w=2" to "pending version=v parent=p[] sent=s revision=t origin=r|w=1 counters",
        // Nothing but a deletion. Builds up to 0.1.3 kept no file ID.
        "t:o:pending:~d^f" to "pending version= revision=t deletions=d[f]",
        "t:o:pending:~d" to "pending version= revision=t deletions=d",

        // An edit without an answer. Development builds kept less of it.
        "t:o:live2-c|w=1:v.a!s&r#k%w=2" to
            "live clock content=c version=v attempt=a sent=s revision=r attemptClock=k counters",
        "t:o:live-c:v.a!s&r#k%w=2" to
            "live legacy content=c version=v attempt=a sent=s revision=r attemptClock=k counters",
        "t:o:retained-c:v.a!s&r#k%w=2" to
            "deleted retained content=c version=v attempt=a sent=s revision=r attemptClock=k counters",
        "t:o:pending|w=1:v.a!s&r#k%w=2" to "clock version=v attempt=a sent=s revision=r attemptClock=k counters",
        "t:o:pending|:v.a!s&r#k%w=2" to "version=v attempt=a sent=s revision=r attemptClock=k counters",
        "t:o:live2-c|w=1:v.a!s" to "live clock content=c version=v attempt=a sent=s",
        "t:o:live2-c|w=1:v.a" to "live clock content=c version=v attempt=a",

        // Deletions without an answer: joined with another one, with an edit, and sent again.
        "t:o:live2-c|w=1:v~d^f" to "live clock content=c version=v deletions=d[f]",
        "t:o:live2-c|w=1:v~d" to "live clock content=c version=v deletions=d",
        "t:o:live2-c|w=1:v~d^" to "live clock content=c version=v deletions=d[]",
        "t:o:deleted:v~d+l^f" to "deleted version=v deletions=d+l[f]",
        "t:o:deleted:v~d+l@w=2^f" to "deleted version=v deletions=d+l@w=2[f]",
        "t:o:retained-c:v~d^f" to "deleted retained content=c version=v deletions=d[f]",
        "t:o:live2-c|w=1:v~d+l@w=2/2;x=1^f^^g,e^h" to
            "live clock content=c version=v deletions=d+l@w=2/2;x=1[f,,g] e[h]",
        "t:o:live2-c|w=1:v~d+l@w=2/2;x=1,e" to "live clock content=c version=v deletions=d+l@w=2/2;x=1 e",
        "t:o:live2-c|w=1:v.a!s&r#k%w=2~d^f" to
            "live clock content=c version=v attempt=a sent=s revision=r attemptClock=k counters deletions=d[f]",
        "t:o:pending|w=1:v.a!s&r#k%w=2~d^f" to
            "clock version=v attempt=a sent=s revision=r attemptClock=k counters deletions=d[f]",
        "t:o:pending:v!s%w=1~d^f" to "pending version=v sent=s revision=t counters deletions=d[f]",
        "t:o:pending:v.p^f!s#r|w=1%w=2~d^g" to
            "pending version=v parent=p[f] sent=s revision=t origin=r|w=1 counters deletions=d[g]"
    )

    @Test
    fun everyFormIsReadAndWrittenBackUnchanged() {
        for ((text, reading) in stored) {
            val receipt = checkNotNull(StoredReceipt.parse(text))
            assertWithMessage(text).that(receipt.reading()).isEqualTo(reading)
            assertWithMessage(text).that(receipt.text).isEqualTo(text)
            assertThat(listOf(receipt.token, receipt.owner)).containsExactly("t", "o").inOrder()
        }
    }

    @Test
    fun whatIsNotUnderstoodIsKept() {
        for (text in listOf("::x:", "t:o:live9-c|:v.!&#%~", "t:o:deleted:v#k.a!s#l%w%x~d~e,,d^")) {
            assertThat(StoredReceipt.parse(text)?.text).isEqualTo(text)
        }
        val others = listOf("", "receipt", "recovered:r", "back:r,s", "t:o:deleted", "t:o:deleted:v:x", "t%o:a:b:c")
        for (text in others) {
            assertThat(StoredReceipt.parse(text)).isNull()
        }
    }

    @Test
    fun agreementsAreWritten() {
        fun agreed(version: DriveVersion, retained: String? = null) =
            StoredReceipt.agreed("t", "o", DriveHike(DriveHike.FORMAT, "hill", version, null), retained).text

        assertThat(agreed(gone)).isEqualTo("t:o:deleted:$GONE")
        assertThat(agreed(gone, "c")).isEqualTo("t:o:retained-c:$GONE")
    }

    @Test
    fun sendsWithoutAnAgreementAreWritten() {
        val first = StoredReceipt.sent("t", "o", live)
        assertThat(first.text).isEqualTo("t:o:pending:$LIVE!$LIVE_CONTENT%$PHONE=1")
        assertThat(first.confirmed(live).text).isEqualTo("t:o:live2-$LIVE_CONTENT|$PHONE=1:$LIVE")
        assertThat(StoredReceipt.sent("t", "o", live, SentDeletion("p", listOf("f", "g")), "r|w=1").text)
            .isEqualTo("t:o:pending:$LIVE.p^f^g!$LIVE_CONTENT#r|w=1%$PHONE=1")
        assertThat(StoredReceipt.sentDeletion("t", "o", gone, gone, "f").text).isEqualTo("t:o:pending:~$GONE^f")
        assertThat(StoredReceipt.sentDeletion("t", "o", gone, gone, null).text).isEqualTo("t:o:pending:~$GONE^")
    }

    @Test
    fun anEditIsAddedToTheAgreement() {
        fun edited(text: String) = StoredReceipt.parse(text)?.withAttempt(live, live, "r", null)?.text
        val attempt = ".$LIVE!$LIVE_CONTENT&r#$GONE%$PHONE=1"

        assertThat(edited("t:o:live2-c|w=1:v~d^f")).isEqualTo("t:o:live2-c|w=1:v$attempt")
        assertThat(edited("t:o:live2-c|w=1:v.a!s&q#k%w=2")).isEqualTo("t:o:live2-c|w=1:v$attempt")
        assertThat(edited("t:o:pending:v!s%w=1")).isEqualTo("t:o:pending|w=1:v$attempt")
        assertThat(edited("t:o:deleted:$LIVE")).isNull()
        assertThat(edited("t:o:deleted:v.$LIVE")).isNull()
    }

    @Test
    fun aDeletionIsAddedToWhatWasSent() {
        fun deleted(text: String, version: DriveVersion = gone) =
            StoredReceipt.parse(text)?.withAttempt(version, gone, "r", "f")?.text

        assertThat(deleted("t:o:live2-c|w=1:v.a!s&r#k%w=2~d"))
            .isEqualTo("t:o:live2-c|w=1:v.a!s&r#k%w=2~d,$GONE^f")
        assertThat(deleted("t:o:deleted:v~$GONE^e")).isEqualTo("t:o:deleted:v~$GONE^e^f")
        // The earlier send of an older build counts as one whose file is not known.
        assertThat(deleted("t:o:deleted:v~$GONE")).isEqualTo("t:o:deleted:v~$GONE^^f")
        assertThat(deleted("t:o:deleted:v~$GONE" + "^e".repeat(8))).isEqualTo("t:o:deleted:v~$GONE^")
        assertThat(deleted("t:o:deleted:v", joined))
            .isEqualTo("t:o:deleted:v~$JOINED+$GONE@$PHONE=1/1;$OTHER=2^f")
    }

    private fun StoredReceipt.reading() = listOfNotNull(
        "live".takeIf { live },
        "legacy".takeIf { legacyLive },
        "deleted".takeIf { deleted },
        "retained".takeIf { retained },
        "pending".takeIf { pending },
        "clock".takeIf { agreedClock != null },
        "content=$content".takeIf { live || retained },
        "version=$version",
        "first".takeIf { firstAttempt != null },
        parent?.let { "parent=${it.reading()}" },
        attempt?.let { "attempt=$it" },
        sentContent?.let { "sent=$it" },
        sentRevision?.let { "revision=$it" },
        attemptClock?.let { "attemptClock=$it" },
        restoreOrigin?.let { "origin=$it" },
        "counters".takeIf { sentClock != null },
        sentDeletions?.let { sent -> "deletions=" + sent.joinToString(" ") { it.reading() } }
    ).joinToString(" ")

    private fun SentDeletion.reading() = proposal + if (files.isEmpty()) "" else files.joinToString(",", "[", "]")

    private companion object {
        val parts = HikePart.entries.associateWith { PartVersion(1, "x") }
        val live = DriveVersion(mapOf("phone" to 1L), parts)
        val gone = DriveVersion(mapOf("phone" to 1L), emptyMap())
        val joined = DriveVersion(mapOf("phone" to 1L, "other" to 2L), parts, retired = setOf("phone"))

        // Digests as earlier builds stored them, never worked out here.
        const val PHONE = "90d3ca40596274366755f833830d53d124f7ca435a36015225b4014c28142649"
        const val OTHER = "042ddf65c822c49714f087726deaa93930c927a8e2043dfa83f6fb87ad1b0c92"
        const val GONE = "d5c96b0f6aab503ce8d8cfe3b9c582af5fed17f2395d27c4ad037945e4d294ed"
        const val LIVE = "363377dcf26a45ce6f00f2b7252debbd2a5611619e3085b40753e04d0d9938c4"
        const val LIVE_CONTENT = "b7fb217694ae2d305e766608d250f797daa984e4ac4b5fa638a729be352f2fcd"
        const val JOINED = "37cb5db44d5a6bba12e5e7a1d72333cab73826cc0380247f4f92436aee8ef1b4"
    }
}
