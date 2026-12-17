package app.openhikes.core.common.watch

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailMessage
import app.openhikes.core.model.WatchTrailPackaging
import app.openhikes.core.model.WatchTrailReceipt
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchTrailWireTest {
    private val trail = WatchTrail(
        hikeId = "8f0c3a52-1d5e-4c1b-9a77-0c0f6b1d2e3f",
        title = "Rinnkendlsteig",
        points = listOf(
            GeoCoordinate(47.53121, 11.76012),
            GeoCoordinate(47.53456, 11.7634),
            GeoCoordinate(47.54, 11.77)
        ),
        pauseIndices = listOf(2),
        junctions = listOf(TrailJunction(212.4, JunctionManeuver.KEEP_LEFT, null)),
        lengthMeters = 1_204.5,
        toleranceMeters = 4.0,
        sentAtEpochMillis = 1_781_510_400_000L,
        distanceUnit = DistanceUnit.IMPERIAL
    )

    private fun reencoded(change: String.() -> String): WatchTrail? = WatchLinkCodec.decodeTrail(
        WatchLinkCodec.encodeTrail(trail)!!.decodeToString().change().encodeToByteArray()
    )?.trail

    @Test
    fun aTrailRoundTripsWithItsRevision() {
        val decoded = WatchLinkCodec.decodeTrail(WatchLinkCodec.encodeTrail(trail)!!)
        val refresh = WatchLinkCodec.decodeTrail(WatchLinkCodec.encodeTrail(trail, isRefresh = true)!!)

        assertThat(decoded).isEqualTo(WatchTrailMessage(trail, isRefresh = false))
        assertThat(decoded!!.trail.revision).isEqualTo(trail.revision)
        assertThat(refresh?.isRefresh).isTrue()
    }

    @Test
    fun theLargestTrailThePhonePacksFitsInOneMessage() {
        // Rounded to five places, as WatchTrailPackaging rounds them, with the longest spellings.
        val points = (0 until WatchTrailPackaging.POINT_BUDGET).map {
            GeoCoordinate((-4_612_345L - it) / 100_000.0, (-12_212_345L - it) / 100_000.0)
        }
        val junctions = (0 until WatchTrail.JUNCTION_BUDGET).map {
            TrailJunction(123_456.7 + it, JunctionManeuver.SHARP_RIGHT, JunctionManeuver.SHARP_LEFT)
        }
        val largest = trail.copy(
            title = "é".repeat(WatchTrail.MAX_TITLE_CHARACTERS),
            points = points,
            pauseIndices = (1 until 100).toList(),
            junctions = junctions,
            lengthMeters = 123_456.789
        )

        val payload = WatchLinkCodec.encodeTrail(largest)

        assertThat(payload).isNotNull()
        assertThat(payload!!.size).isLessThan(WatchLinkCodec.MAX_TRAIL_PAYLOAD_BYTES)
        assertThat(WatchLinkCodec.decodeTrail(payload)?.trail).isEqualTo(largest)
    }

    @Test
    fun aTrailFromAnotherVersionOrMalformedIsRefused() {
        assertThat(reencoded { replace("\"schemaVersion\":1", "\"schemaVersion\":2") }).isNull()
        assertThat(reencoded { replace("47.53121,", "") }).isNull()
        assertThat(reencoded { replace("47.53121", "97.5") }).isNull()
        assertThat(reencoded { replace("\"pauseIndices\":[2]", "\"pauseIndices\":[3]") }).isNull()
        assertThat(reencoded { replace("\"pauseIndices\":[2]", "\"pauseIndices\":[2,2]") }).isNull()
        assertThat(reencoded { replace("keepLeft", "uTurn") }).isNull()
        assertThat(reencoded { replace("\"imperial\"", "\"furlongs\"") }).isNull()
        assertThat(reencoded { replace("\"lengthMeters\":1204.5", "\"lengthMeters\":0.0") }).isNull()
        assertThat(WatchLinkCodec.decodeTrail("not json".encodeToByteArray())).isNull()
        assertThat(WatchLinkCodec.decodeTrail(ByteArray(WatchLinkCodec.MAX_TRAIL_PAYLOAD_BYTES + 1))).isNull()
    }

    @Test
    fun receiptsChecksAndRemovalsRoundTripAndRefuseBlankIds() {
        val receipt = WatchTrailReceipt.of(trail)

        assertThat(WatchLinkCodec.decodeTrailReceipt(WatchLinkCodec.encodeTrailReceipt(receipt))).isEqualTo(receipt)
        assertThat(WatchLinkCodec.decodeTrailCheck(WatchLinkCodec.encodeTrailCheck(listOf(receipt))))
            .containsExactly(receipt)
        assertThat(WatchLinkCodec.decodeTrailsGone(WatchLinkCodec.encodeTrailsGone(listOf("a", "b"))))
            .containsExactly("a", "b").inOrder()
        assertThat(WatchLinkCodec.decodeTrailReceipt(WatchLinkCodec.encodeTrailReceipt(WatchTrailReceipt(" ", "r"))))
            .isNull()
        assertThat(WatchLinkCodec.decodeTrailsGone(WatchLinkCodec.encodeTrailsGone(listOf("")))).isNull()
    }
}
