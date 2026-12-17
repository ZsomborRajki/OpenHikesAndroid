package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SharedHikeLinkIdTest {
    private val id = "Ab3dEf6hIj9lMn2pQr5tUv"

    @Test
    fun anIdIsExactly22LettersAndDigits() {
        assertThat(SharedHikeLinkId.parse(id)?.value).isEqualTo(id)
        assertThat(SharedHikeLinkId.parse(id.dropLast(1))).isNull()
        assertThat(SharedHikeLinkId.parse(id + "x")).isNull()
        assertThat(SharedHikeLinkId.parse(id.dropLast(1) + "-")).isNull()
        assertThat(SharedHikeLinkId.parse(id.dropLast(1) + "_")).isNull()
        assertThat(SharedHikeLinkId.parse("é".repeat(22))).isNull()
        assertThat(SharedHikeLinkId.parse("٣".repeat(22))).isNull()
        assertThat(SharedHikeLinkId.parse("../" + id.drop(3))).isNull()
        assertThat(SharedHikeLinkId.parse(null)).isNull()
        assertThat(SharedHikeLinkId.parse("")).isNull()
    }

    @Test
    fun aSharedHikesAddressGivesItsId() {
        assertThat(SharedHikeLinkId.fromLink("https://openhikes.app/$id")?.value).isEqualTo(id)
        assertThat(SharedHikeLinkId.fromLink("https://OpenHikes.App/$id")?.value).isEqualTo(id)
        assertThat(SharedHikeLinkId.fromLink("https://openhikes.app/$id/")?.value).isEqualTo(id)
        assertThat(SharedHikeLinkId.fromLink("https://openhikes.app/$id?utm_source=chat#top")?.value).isEqualTo(id)
    }

    @Test
    fun everyOtherAddressGivesNothing() {
        listOf(
            "http://openhikes.app/$id",
            "openhikes://openhikes.app/$id",
            "https://tiles.openhikes.app/$id",
            "https://openhikes.app.example.com/$id",
            "https://evil.example/$id",
            "https://openhikes.app:8443/$id",
            "https://someone@openhikes.app/$id",
            "https://openhikes.app/$id/edit",
            "https://openhikes.app/api/hikes/$id",
            "https://openhikes.app//$id",
            "https://openhikes.app/",
            "https://openhikes.app",
            "https://openhikes.app/privacy",
            "https://openhikes.app/%41b3dEf6hIj9lMn2pQr5tUv",
            "https://openhikes.app/$id x",
            "not a link",
            null
        ).forEach { link ->
            assertThat(SharedHikeLinkId.fromLink(link)).isNull()
        }
    }
}
