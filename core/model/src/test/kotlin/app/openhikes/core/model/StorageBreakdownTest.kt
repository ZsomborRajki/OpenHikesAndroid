package app.openhikes.core.model

import app.openhikes.core.model.StorageBreakdown.Part
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StorageBreakdownTest {
    @Test
    fun totalAddsEveryPart() {
        val breakdown = StorageBreakdown(offlineMapsBytes = 2_000L, photoBytes = 300L, mapCacheBytes = 45L)

        assertThat(breakdown.totalBytes).isEqualTo(2_345L)
        assertThat(breakdown.bytesOf(Part.OFFLINE_MAPS)).isEqualTo(2_000L)
        assertThat(breakdown.bytesOf(Part.PHOTOS)).isEqualTo(300L)
        assertThat(breakdown.bytesOf(Part.MAP_CACHE)).isEqualTo(45L)
    }

    @Test
    fun nothingStoredDrawsNoSegment() {
        val breakdown = StorageBreakdown(offlineMapsBytes = 0L, photoBytes = 0L, mapCacheBytes = 0L)

        Part.entries.forEach { part -> assertThat(breakdown.shareOf(part)).isEqualTo(0.0) }
    }

    @Test
    fun sharesFillTheBarInProportion() {
        val breakdown = StorageBreakdown(offlineMapsBytes = 600L, photoBytes = 300L, mapCacheBytes = 100L)

        assertThat(breakdown.shareOf(Part.OFFLINE_MAPS)).isWithin(1e-9).of(0.6)
        assertThat(breakdown.shareOf(Part.PHOTOS)).isWithin(1e-9).of(0.3)
        assertThat(breakdown.shareOf(Part.MAP_CACHE)).isWithin(1e-9).of(0.1)
    }

    @Test
    fun aTinyPartIsStillASegmentThatCanBeSeen() {
        val breakdown = StorageBreakdown(
            offlineMapsBytes = 4_000_000_000L,
            photoBytes = 0L,
            mapCacheBytes = 3_000_000L
        )

        val cacheShare = breakdown.shareOf(Part.MAP_CACHE)
        assertThat(cacheShare).isGreaterThan(0.019)
        assertThat(breakdown.shareOf(Part.PHOTOS)).isEqualTo(0.0)
        val whole = Part.entries.sumOf(breakdown::shareOf)
        assertThat(whole).isWithin(1e-9).of(1.0)
    }

    @Test
    fun negativeAmountsCountAsNothing() {
        val breakdown = StorageBreakdown(offlineMapsBytes = -5L, photoBytes = 10L, mapCacheBytes = 0L)

        assertThat(breakdown.totalBytes).isEqualTo(10L)
        assertThat(breakdown.shareOf(Part.PHOTOS)).isWithin(1e-9).of(1.0)
    }
}
