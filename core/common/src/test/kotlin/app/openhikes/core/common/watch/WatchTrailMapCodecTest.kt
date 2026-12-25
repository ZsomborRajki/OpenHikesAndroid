package app.openhikes.core.common.watch

import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.WatchMapBlock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class WatchTrailMapCodecTest {
    private val square = TileAddress(16, 34_312, 23_036)
    private val block = WatchMapBlock(listOf(square, TileAddress(16, 34_313, 23_036)))

    @Test
    fun aRequestCrossesWhole() {
        val request = WatchMapRequest("hike-1", block)

        assertThat(WatchTrailMapCodec.decodeRequest(WatchTrailMapCodec.encodeRequest(request))).isEqualTo(request)
    }

    @Test
    fun aRequestThatIsNoBlockOfAHikeIsIgnored() {
        val refused = listOf(
            """{"schemaVersion":2,"hikeId":"hike-1","zoom":16,"squares":[34312,23036]}""",
            """{"schemaVersion":1,"hikeId":" ","zoom":16,"squares":[34312,23036]}""",
            """{"schemaVersion":1,"hikeId":"hike-1","zoom":16,"squares":[34312]}""",
            """{"schemaVersion":1,"hikeId":"hike-1","zoom":16,"squares":[]}""",
            """{"schemaVersion":1,"hikeId":"hike-1","zoom":16,"squares":[34312,23036,1,1]}""",
            """{"schemaVersion":1,"hikeId":"hike-1","zoom":-1,"squares":[0,0]}""",
            """{"schemaVersion":1,"hikeId":"${"h".repeat(129)}","zoom":16,"squares":[34312,23036]}""",
            """{"schemaVersion":1"""
        )

        for (message in refused) {
            assertWithMessage(message).that(WatchTrailMapCodec.decodeRequest(message.encodeToByteArray())).isNull()
        }
    }

    @Test
    fun aPictureCrossesWholeAndTheLargestFitsOneMessage() {
        val image = ByteArray(WatchTrailMapCodec.MAX_IMAGE_BYTES) { it.toByte() }

        val message = checkNotNull(WatchTrailMapCodec.encodePicture(WatchMapPicture(square, image)))
        val arrived = checkNotNull(WatchTrailMapCodec.decodePicture(message))

        assertThat(message.size).isAtMost(WatchLinkCodec.MAX_TRAIL_PAYLOAD_BYTES)
        assertThat(arrived.square).isEqualTo(square)
        assertThat(arrived.image).isEqualTo(image)
    }

    @Test
    fun aSquareThePhoneCouldNotDrawCrossesWithoutAPicture() {
        val message = checkNotNull(WatchTrailMapCodec.encodePicture(WatchMapPicture(square, image = null)))

        val arrived = checkNotNull(WatchTrailMapCodec.decodePicture(message))

        assertThat(arrived.square).isEqualTo(square)
        assertThat(arrived.image).isNull()
    }

    @Test
    fun aPictureTooLargeIsNotSentAndABrokenOneIsIgnored() {
        val tooLarge = WatchMapPicture(square, ByteArray(WatchTrailMapCodec.MAX_IMAGE_BYTES + 1))
        assertThat(WatchTrailMapCodec.encodePicture(tooLarge)).isNull()

        val refused = listOf(
            """{"schemaVersion":2,"zoom":16,"x":1,"y":1,"data":"AAAA"}""",
            """{"schemaVersion":1,"zoom":2,"x":4,"y":1,"data":"AAAA"}""",
            """{"schemaVersion":1,"zoom":16,"x":1,"y":1,"data":"not base64"}""",
            """{"schemaVersion":1,"zoom":16,"x":1,"y":1,"data":""}""",
            """{"schemaVersion":1,"zoom":16}"""
        )
        for (message in refused) {
            assertWithMessage(message).that(WatchTrailMapCodec.decodePicture(message.encodeToByteArray())).isNull()
        }
    }
}
