package app.openhikes.core.common.places

import app.openhikes.core.model.GeoCoordinate
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CommonsPhotoQueryGeosearchTest {
    @Test
    fun buildsGeosearchAndBatchedImageInfoUrls() {
        val geoUrl = CommonsPhotoQuery.geosearchUrl(GeoCoordinate(47.668, 13.025), radiusMeters = 12_000.0)
        assertThat(geoUrl).contains("list=geosearch")
        assertThat(geoUrl).contains("gsradius=10000")
        assertThat(geoUrl).contains("gsnamespace=6")

        val infoUrl = CommonsPhotoQuery.imageInfoUrl(listOf(10, 20, 10))
        assertThat(infoUrl).contains("pageids=10%7C20")
    }

    @Test
    fun decodesGeosearchCandidates() {
        val geosearchJson = """
            {
              "query": {
                "geosearch": [
                  {"pageid": 10, "title": "File:Gorge.jpg", "lat": 47.674, "lon": 13.019}
                ]
              }
            }
        """.trimIndent().encodeToByteArray()
        val candidates = CommonsPhotoQuery.decodeGeosearchCandidates(geosearchJson)
        assertThat(candidates).hasSize(1)
        assertThat(candidates.single().pageId).isEqualTo(10)
    }

    @Test
    fun decodesBatchedImageInfoMetadataAndFiltersLicenses() {
        val infoJson = """
            {
              "query": {
                "pages": [
                  {
                    "pageid": 10,
                    "imageinfo": [
                      {
                        "mime": "image/jpeg",
                        "width": 1600,
                        "timestamp": "2024-07-01T10:00:00Z",
                        "sha1": "abc123",
                        "thumburl": "https://upload.wikimedia.org/wikipedia/commons/thumb/a/a1/Gorge.jpg/960px-Gorge.jpg",
                        "descriptionurl": "https://commons.wikimedia.org/wiki/File:Gorge.jpg",
                        "extmetadata": {
                          "Artist": {"value": "<a href=\"x\">User:Clara Berg</a>"},
                          "DateTimeOriginal": {"value": "<time datetime=\"2024-06-15T08:30:00Z\">15 June 2024</time>"},
                          "LicenseShortName": {"value": "CC BY-SA 4.0"},
                          "LicenseUrl": {"value": "https://creativecommons.org/licenses/by-sa/4.0/"}
                        }
                      }
                    ]
                  },
                  {
                    "pageid": 20,
                    "imageinfo": [
                      {
                        "mime": "image/jpeg",
                        "width": 1600,
                        "thumburl": "https://upload.wikimedia.org/a.jpg",
                        "descriptionurl": "https://commons.wikimedia.org/wiki/File:NC.jpg",
                        "extmetadata": {
                          "LicenseShortName": {"value": "CC BY-NC 4.0"}
                        }
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent().encodeToByteArray()

        val result = CommonsPhotoQuery.decodeImageInfo(infoJson)
        assertThat(result.answeredPageIds).containsExactly(10, 20)
        assertThat(result.files).hasSize(1)
        assertThat(result.files.single().credit.author).isEqualTo("Clara Berg")
        assertThat(result.files.single().capturedAtEpochMillis).isGreaterThan(0L)
    }

    @Test
    fun commonsDateHandlesExifAndUploadFallback() {
        val exif = CommonsDate.parseEpochMillis("2023:08:14 09:15:00", null)
        assertThat(exif).isGreaterThan(0L)
        val invalidYear = CommonsDate.parseOriginal("1700-01-01 00:00:00")
        assertThat(invalidYear).isNull()
        val fallback = CommonsDate.parseEpochMillis("not a date", "2024-01-02T03:04:05Z")
        assertThat(fallback).isGreaterThan(0L)
    }
}
