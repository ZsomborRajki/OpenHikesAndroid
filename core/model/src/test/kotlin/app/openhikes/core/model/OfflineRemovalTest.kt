package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Trying a failed removal again removes the same files or fewer, never what changed since. */
class OfflineRemovalTest {
    private val slovenia = country(build = "20261117")
    private val newer = country(build = "20261201")
    private val installed = OfflineCountriesState(
        offered = listOf(slovenia),
        installed = mapOf("SI" to InstalledCountryRecord(slovenia, 1L, hasDetail = true, hasElevation = true))
    )

    @Test
    fun cancelTriesAgainOnlyTheSameDownload() {
        val downloading = OfflineCountriesState(downloads = mapOf("SI" to download(slovenia, BASEMAP_AND_DETAIL)))
        val failed = requireNotNull(downloading.removalOf(OfflineRemovalKind.CANCEL_DOWNLOAD, "SI"))

        // A new try of the same download is still the one the hiker wanted stopped.
        val retried = downloading.copy(downloads = mapOf("SI" to download(slovenia, BASEMAP_AND_DETAIL, attempt = 9)))
        assertThat(retried.retryOf(failed)).isEqualTo(failed)
        assertThat(OfflineCountriesState().retryOf(failed)).isNull()
        assertThat(downloading.copy(downloads = mapOf("SI" to download(newer, BASEMAP_AND_DETAIL))).retryOf(failed))
            .isNull()
        assertThat(downloading.copy(downloads = mapOf("SI" to download(slovenia, listOf(DETAIL)))).retryOf(failed))
            .isNull()
    }

    @Test
    fun deleteTriesAgainOnlyTheSameBuildWithTheSameFilesAndNoNewDownload() {
        val failed = requireNotNull(installed.removalOf(OfflineRemovalKind.DELETE_COUNTRY, "SI"))
        assertThat(failed.installed?.roles).containsExactly(BASEMAP, DETAIL, ELEVATION)

        assertThat(installed.retryOf(failed)).isEqualTo(failed)
        assertThat(OfflineCountriesState().retryOf(failed)).isNull()
        val updated = installed.copy(
            installed = mapOf("SI" to InstalledCountryRecord(newer, 2L, hasDetail = true, hasElevation = true))
        )
        assertThat(updated.retryOf(failed)).isNull()
        val trimmed = installed.copy(
            installed = mapOf("SI" to InstalledCountryRecord(slovenia, 1L, hasDetail = false, hasElevation = true))
        )
        assertThat(trimmed.retryOf(failed)).isNull()
        val updateStarted = installed.copy(downloads = mapOf("SI" to download(newer, listOf(BASEMAP))))
        assertThat(updateStarted.retryOf(failed)).isNull()
    }

    @Test
    fun deleteThatCanceledADownloadBeforeFailingTriesAgainWithoutIt() {
        val updating = installed.copy(downloads = mapOf("SI" to download(newer, listOf(BASEMAP))))
        val failed = requireNotNull(updating.removalOf(OfflineRemovalKind.DELETE_COUNTRY, "SI"))

        assertThat(installed.retryOf(failed)?.installed).isEqualTo(failed.installed)
        assertThat(updating.retryOf(failed)).isEqualTo(failed)
    }

    @Test
    fun removingExtrasTriesAgainOnlyThoseStillOffered() {
        val bothOff = installed.copy(includesDetail = false, includesElevation = false)
        val failed = requireNotNull(bothOff.removalOf(OfflineRemovalKind.REMOVE_EXTRAS, "SI"))
        assertThat(failed.extras).containsExactly(OfflineCountryExtra.DETAIL, OfflineCountryExtra.ELEVATION)

        val elevationBackOn = bothOff.copy(includesElevation = true)
        assertThat(elevationBackOn.retryOf(failed)?.installed?.roles).containsExactly(DETAIL)
        assertThat(elevationBackOn.retryOf(failed)?.extras).containsExactly(OfflineCountryExtra.DETAIL)
        assertThat(installed.retryOf(failed)).isNull()

        // Only Extra Detail was asked to go: turning Elevation Data off since adds nothing to the retry.
        val detailOnly = requireNotNull(
            installed.copy(includesDetail = false).removalOf(OfflineRemovalKind.REMOVE_EXTRAS, "SI")
        )
        assertThat(bothOff.retryOf(detailOnly)?.installed?.roles).containsExactly(DETAIL)
    }

    @Test
    fun nothingToRemoveIsNoRemoval() {
        assertThat(OfflineCountriesState().removalOf(OfflineRemovalKind.CANCEL_DOWNLOAD, "SI")).isNull()
        assertThat(OfflineCountriesState().removalOf(OfflineRemovalKind.DELETE_COUNTRY, "SI")).isNull()
        assertThat(installed.removalOf(OfflineRemovalKind.REMOVE_EXTRAS, "SI")).isNull()
    }

    private fun download(country: OfflineCountry, roles: List<OfflineFileRole>, attempt: Long = 1L) =
        OfflineCountryDownload(
            country = country,
            roles = roles,
            phase = OfflineDownloadPhase.DOWNLOADING,
            attemptId = attempt
        )

    private fun country(build: String): OfflineCountry = OfflineCountry(
        id = "SI",
        build = build,
        schema = OfflineCountryManifest.READABLE_SCHEMA,
        bounds = OfflineBounds(13.6, 45.45, 16.6, 46.85),
        files = listOf(
            file(BASEMAP, "countries/SI-$build.pmtiles"),
            file(DETAIL, "countries/SI-detail-$build.pmtiles"),
            file(ELEVATION, "countries/SI-elevation-$build.pmtiles")
        )
    )

    private fun file(role: OfflineFileRole, path: String) = OfflineCountryFile(
        role = role,
        path = path,
        byteCount = 100L,
        sha256 = "0".repeat(64),
        minimumZoom = 0,
        maximumZoom = 14
    )

    private companion object {
        val BASEMAP = OfflineFileRole.BASEMAP
        val DETAIL = OfflineFileRole.DETAIL
        val ELEVATION = OfflineFileRole.ELEVATION
        val BASEMAP_AND_DETAIL = listOf(BASEMAP, DETAIL)
    }
}
