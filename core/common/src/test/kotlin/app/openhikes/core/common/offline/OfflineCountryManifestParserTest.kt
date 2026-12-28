package app.openhikes.core.common.offline

import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.PendingCountryDownload
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class OfflineCountryManifestParserTest {
    @Test
    fun catalogAreaKeepsItsTrailGraphAndPlacesAsFilesEveryDownloadTakes() {
        val manifest = OfflineCountryManifestParser.parseCatalog(ANDORRA_CATALOG)

        val andorra = manifest.readableCountries.single()
        assertThat(andorra.files.map { it.role.wireName }).containsExactly(
            "basemap",
            "extras",
            "detail",
            "detail-extras",
            "trails",
            "elevation",
            "routing",
            "places"
        ).inOrder()
        assertThat(andorra.files.all { it.hasSafeName }).isTrue()
        assertThat(andorra.files(withDetail = false, withElevation = false).map { it.role.wireName })
            .containsExactly("basemap", "extras", "trails", "routing", "places")
            .inOrder()
    }

    @Test
    fun deviceIndexKeepsTheTrailGraphAndPlacesFilesItOwns() {
        val andorra = OfflineCountryManifestParser.parseCatalog(ANDORRA_CATALOG).readableCountries.single()
        val record = InstalledCountryRecord(country = andorra, installedAtEpochMillis = 1L)

        val reread = OfflineCountryManifestParser.parseStrictRecords(
            OfflineCountryManifestParser.encodeRecords(listOf(record))
        )

        assertThat(reread).containsExactly(record)
        assertThat(reread.single().files.map { it.fileName }).containsExactly(
            "AD-20261201.pmtiles",
            "AD-extras-20261201.pmtiles",
            "AD-trails-20261201.pmtiles",
            "AD-routing-20261201.pmtiles",
            "AD-places-20261201.pmtiles"
        ).inOrder()
    }

    @Test
    fun aPendingSelectionMustIdentifyFilesExactlyOnceAndLeaveTheWholeCountryReadable() {
        val andorra = OfflineCountryManifestParser.parseCatalog(ANDORRA_CATALOG).readableCountries.single()
        val detail = PendingCountryDownload(andorra, listOf(OfflineFileRole.DETAIL))
        val parser = OfflineCountryManifestParser
        assertThat(parser.parseStrictPending(parser.encodePending(listOf(detail)))).containsExactly(detail)

        val files = andorra.files.filterNot { it.role == OfflineFileRole.DETAIL }
        val unsafe = andorra.files.last().copy(path = "countries/AD-places-2026120x.pmtiles")
        for (invalid in listOf(
            listOf(detail, detail),
            listOf(detail.copy(roles = emptyList())),
            listOf(detail.copy(roles = detail.roles + detail.roles)),
            listOf(detail.copy(country = andorra.copy(files = files))),
            listOf(detail.copy(country = andorra.copy(files = andorra.files.dropLast(1) + unsafe)))
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                parser.parseStrictPending(parser.encodePending(invalid))
            }
        }
    }

    private companion object {
        /** Andorra as `countries/manifest.json` lists it, with the places file the server adds beside routing. */
        val ANDORRA_CATALOG = """
            {
              "version": 1,
              "countries": [
                {
                  "id": "AD",
                  "names": {},
                  "build": "20261201",
                  "schema": 4,
                  "extrasGeneration": 2,
                  "bounds": { "west": 1.3623, "south": 42.3991, "east": 1.7908, "north": 42.6824 },
                  "outline": [[[1.4, 42.4], [1.7, 42.4], [1.7, 42.6], [1.4, 42.6], [1.4, 42.4]]],
                  "files": [
                    ${file("basemap", "AD-20261201.pmtiles", 0, 14)},
                    ${file("extras", "AD-extras-20261201.pmtiles", 0, 14)},
                    ${file("detail", "AD-detail-20261201.pmtiles", 15, 15)},
                    ${file("detail-extras", "AD-detail-extras-20261201.pmtiles", 15, 15)},
                    ${file("trails", "AD-trails-20261201.pmtiles", 11, 11)},
                    ${file("elevation", "AD-elevation-20261201.pmtiles", 12, 12)},
                    ${file("routing", "AD-routing-20261201.pmtiles", 12, 12)},
                    ${file("places", "AD-places-20261201.pmtiles", 9, 9)}
                  ]
                }
              ]
            }
        """.trimIndent()

        fun file(role: String, name: String, minimumZoom: Int, maximumZoom: Int): String = """
            {
              "bytes": 1000,
              "maximumZoom": $maximumZoom,
              "minimumZoom": $minimumZoom,
              "path": "countries/$name",
              "role": "$role",
              "sha256": "${"c".repeat(SHA256_HEX_LENGTH)}"
            }
        """.trimIndent()

        const val SHA256_HEX_LENGTH = 64
    }
}
