package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.security.SecureRandom
import org.junit.Test

class HikeLinkKeyTest {
    private val key = checkNotNull(HikeLinkKey.parse("0123456789abcdef".repeat(4)))

    /** The site's own suite (`src/worker/link-key.test.ts`) pins the same pairs. */
    @Test
    fun aKeyOpensTheIdTheSiteWorksOut() {
        assertThat(key.linkId.value).isEqualTo("ebNqj4YnC5iVeK4bgJgUgA")
        assertThat(HikeLinkKey.parse("00".repeat(32))?.linkId?.value).isEqualTo("o4u6IEc9ouO8UEWEeefQoP")
        assertThat(HikeLinkKey.parse("ff".repeat(32))?.linkId?.value).isEqualTo("QlUrY1N8Y7kqRFViOuocxH")
    }

    @Test
    fun aLinkIsTheAddressThisAppOpens() {
        assertThat(key.linkId.url).isEqualTo("https://openhikes.app/ebNqj4YnC5iVeK4bgJgUgA")
        assertThat(SharedHikeLinkId.fromLink(key.linkId.url)).isEqualTo(key.linkId)
    }

    @Test
    fun everyKeyMadeIsNewAndReadsBack() {
        val random = SecureRandom()
        val keys = List(50) { HikeLinkKey.make(random) }

        assertThat(keys.map { it.value }.toSet()).hasSize(50)
        assertThat(keys.map { it.linkId.value }.toSet()).hasSize(50)
        assertThat(keys.map { HikeLinkKey.parse(it.value) }).isEqualTo(keys)
    }

    @Test
    fun nothingElseIsAKey() {
        assertThat(HikeLinkKey.parse(null)).isNull()
        assertThat(HikeLinkKey.parse(key.value.dropLast(1))).isNull()
        assertThat(HikeLinkKey.parse(key.value.uppercase())).isNull()
        assertThat(HikeLinkKey.parse(key.value + "\n")).isNull()
    }

    @Test
    fun aKeyIsNeverWrittenOutByAccident() {
        assertThat("$key").doesNotContain(key.value)
    }
}
