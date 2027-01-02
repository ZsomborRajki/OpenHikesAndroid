package app.openhikes.core.common.community

import app.openhikes.core.common.OverpassRemarkException
import app.openhikes.core.common.OverpassRemarkKind
import app.openhikes.core.model.WaymarkColor
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class CuratedTrailOverpassDecoderTest {
    @Test
    fun decodesListingAndGeometryResponsesAndRejectsUnsafeWebsites() {
        val listingJson = """
            {
              "elements": [
                {
                  "type": "relation",
                  "id": 411,
                  "bounds": {"minlat": 47.66, "minlon": 13.01, "maxlat": 47.68, "maxlon": 13.03},
                  "tags": {"type": "route", "route": "hiking", "name": "Almbachklamm"}
                },
                {
                  "type": "relation",
                  "id": 999,
                  "bounds": {"minlat": 46.0, "minlon": 10.0, "maxlat": 48.0, "maxlon": 13.0},
                  "tags": {"type": "route", "route": "hiking", "name": "Trans-Alpine E5"}
                }
              ]
            }
        """.trimIndent().encodeToByteArray()

        val listings = CuratedTrailOverpassDecoder.fromListing(listingJson)
        assertThat(listings.map { it.relationId }).containsExactly(411L)

        val geomJson = """
            {
              "elements": [
                {
                  "type": "relation",
                  "id": 411,
                  "tags": {
                    "type": "route",
                    "route": "hiking",
                    "name": "Almbachklamm",
                    "colour": "grey",
                    "website": "javascript:alert(1)"
                  },
                  "members": [
                    {
                      "type": "way",
                      "role": "",
                      "geometry": [
                        {"lat": 47.6680, "lon": 13.0250},
                        {"lat": 47.6740, "lon": 13.0190}
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent().encodeToByteArray()

        val trail = CuratedTrailOverpassDecoder.fromListingWithLines(geomJson).single()
        assertThat(trail.relationId).isEqualTo(411L)
        assertThat(trail.facts.waymark?.color).isEqualTo(WaymarkColor.GRAY)
        assertThat(trail.facts.websiteUrl).isNull()
    }

    @Test
    fun throwsOverpassRemarkExceptionOnRateLimitRemark() {
        val busyJson = """{"remark": "runtime error: Query timed out", "elements": []}""".encodeToByteArray()
        val error = assertThrows(OverpassRemarkException::class.java) {
            CuratedTrailOverpassDecoder.fromListing(busyJson)
        }
        assertThat(error.kind).isEqualTo(OverpassRemarkKind.BUSY_OR_ABORTED)
    }

    @Test
    fun throwsOverpassRemarkExceptionEvenWhenPartialElementsArePresent() {
        val partialTimeoutJson = """
            {
              "elements": [
                {
                  "type": "relation",
                  "id": 411,
                  "tags": {"type": "route", "route": "hiking", "name": "Almbachklamm"},
                  "members": [
                    {
                      "type": "way",
                      "role": "",
                      "geometry": [
                        {"lat": 47.6680, "lon": 13.0250},
                        {"lat": 47.6740, "lon": 13.0190}
                      ]
                    }
                  ]
                }
              ],
              "remark": "runtime error: Query timed out in \"query\" at line 1 after 25 seconds."
            }
        """.trimIndent().encodeToByteArray()

        val error = assertThrows(OverpassRemarkException::class.java) {
            CuratedTrailOverpassDecoder.fromListingWithLines(partialTimeoutJson)
        }
        assertThat(error.kind).isEqualTo(OverpassRemarkKind.BUSY_OR_ABORTED)
    }
}
