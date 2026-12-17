package app.openhikes.core.ui.format

import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StorageSizeFormatterTest {
    private val words: StorageSizeWords
        get() = ResourceFormatterWords(RuntimeEnvironment.getApplication())

    @Test
    fun formatsBytesKilobytesMegabytesAndGigabytes() {
        assertThat(StorageSizeFormatter.formatBytes(0L, words, Locale.US)).isEqualTo("0 B")
        assertThat(StorageSizeFormatter.formatBytes(512L, words, Locale.US)).isEqualTo("512 B")
        assertThat(StorageSizeFormatter.formatBytes(12_400L, words, Locale.US)).isEqualTo("12 KB")
        assertThat(StorageSizeFormatter.formatBytes(735_373_771L, words, Locale.US)).isEqualTo("735 MB")
        assertThat(StorageSizeFormatter.formatBytes(1_466_648_580L, words, Locale.US)).isEqualTo("1.47 GB")
        assertThat(StorageSizeFormatter.formatBytes(12_340_000_000L, words, Locale.US)).isEqualTo("12.3 GB")
    }

    @Test
    @Config(qualifiers = "fr")
    fun frenchWritesOctetsWithItsOwnDecimalComma() {
        val french = Locale.FRENCH
        assertThat(StorageSizeFormatter.formatBytes(512L, words, french)).isEqualTo("512 o")
        assertThat(StorageSizeFormatter.formatBytes(735_373_771L, words, french)).isEqualTo("735 Mo")
        assertThat(StorageSizeFormatter.formatBytes(1_466_648_580L, words, french)).isEqualTo("1,47 Go")
    }

    @Test
    @Config(qualifiers = "ru")
    fun russianWritesCyrillicUnits() {
        val russian = Locale.forLanguageTag("ru")
        assertThat(StorageSizeFormatter.formatBytes(12_400L, words, russian)).isEqualTo("12 КБ")
        assertThat(StorageSizeFormatter.formatBytes(12_340_000_000L, words, russian)).isEqualTo("12,3 ГБ")
    }
}
