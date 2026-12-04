package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkShareOfferedPhotosTest {
    private val hikeId = HikeId("h1")
    private val start = 1_800_000_000_000L
    private val end = start + 3_600_000L
    private val license = HikePhotoLicense(
        name = "CC BY-SA 4.0",
        url = "https://creativecommons.org/licenses/by-sa/4.0/",
        sourceUrl = "https://commons.wikimedia.org/wiki/File:Summit.jpg"
    )

    @Test
    fun putsWalkPhotosBeforeOtherHikePhotos() {
        val earlier = photo(id = "earlier", capturedAt = start - 86_400_000L)
        val during = photo(id = "during", capturedAt = start + 600_000L)

        val offered = WalkShareOfferedPhotos.select(listOf(earlier, during), start, end)

        assertThat(offered.map { it.id }).containsExactly("during", "earlier").inOrder()
    }

    @Test
    fun preservesOrderWithinWalkedAndOtherGroups() {
        val firstOther = photo("o1", start - 7_200_000L)
        val firstWalked = photo("w1", start + 1_800_000L)
        val secondOther = photo("o2", end + 600_000L)
        val secondWalked = photo("w2", start + 300_000L)
        val lastWalked = photo("w3", start)
        val lastOther = photo("o3", start - 60_000L)
        val placeOnly = photo("p1", start + 900_000L, isPlaceOnly = true)

        val offered = WalkShareOfferedPhotos.select(
            listOf(firstOther, firstWalked, placeOnly, secondOther, secondWalked, lastWalked, lastOther),
            start,
            end
        )

        assertThat(offered.map { it.id })
            .containsExactly("w1", "w2", "w3", "o1", "o2", "o3")
            .inOrder()
    }

    @Test
    fun excludesPlaceOnlyAndWikimediaCommonsLicensedPhotos() {
        val own = photo("own", start + 600_000L)
        val placeOnly = photo("place", start + 900_000L, isPlaceOnly = true)
        val commons = photo("commons", start + 1_200_000L, license = license)

        val offered = WalkShareOfferedPhotos.select(listOf(own, placeOnly, commons), start, end)

        assertThat(offered.map { it.id }).containsExactly("own")
    }

    private fun photo(
        id: String,
        capturedAt: Long,
        isPlaceOnly: Boolean = false,
        license: HikePhotoLicense? = null
    ): HikePhoto = HikePhoto(
        id = id,
        hikeId = hikeId,
        capturedAtEpochMillis = capturedAt,
        isPlaceOnly = isPlaceOnly,
        license = license
    )
}
