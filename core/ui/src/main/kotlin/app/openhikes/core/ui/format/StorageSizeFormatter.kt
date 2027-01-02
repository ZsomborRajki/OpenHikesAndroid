package app.openhikes.core.ui.format

import androidx.compose.runtime.Composable
import app.openhikes.core.model.WordsLocale
import java.text.NumberFormat
import java.util.Locale

/**
 * Locale-aware decimal file-size formatter matching SI units (KB, MB, GB) for offline country downloads.
 *
 * The figure is in the digits of the app's language (see [WordsLocale]) and the unit
 * comes from [StorageSizeWords]: ICU's own English units are `byte` and `kB`, not the `B` and `KB`
 * the app writes, so they are string resources like the app's other words.
 */
object StorageSizeFormatter {
    private const val KILOBYTE = 1_000.0
    private const val MEGABYTE = 1_000_000.0
    private const val GIGABYTE = 1_000_000_000.0
    private const val HIGH_VALUE_THRESHOLD = 100.0
    private const val TEN_THRESHOLD = 10.0

    fun formatBytes(bytes: Long, words: StorageSizeWords, locale: Locale = Locale.getDefault()): String {
        val figures = WordsLocale.of(locale)
        val safe = bytes.coerceAtLeast(0L).toDouble()
        return when {
            safe >= GIGABYTE -> {
                val gb = safe / GIGABYTE
                val decimals = when {
                    gb >= HIGH_VALUE_THRESHOLD -> 0
                    gb >= TEN_THRESHOLD -> 1
                    else -> 2
                }
                words.gigabytes(formatNumber(gb, decimals, figures))
            }

            safe >= MEGABYTE -> {
                val mb = safe / MEGABYTE
                val decimals = if (mb >= HIGH_VALUE_THRESHOLD) 0 else 1
                words.megabytes(formatNumber(mb, decimals, figures))
            }

            safe >= KILOBYTE -> words.kilobytes(formatNumber(safe / KILOBYTE, 0, figures))
            else -> words.bytes(formatNumber(safe, 0, figures))
        }
    }

    private fun formatNumber(value: Double, fractionDigits: Int, locale: Locale): String {
        val formatter = NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = fractionDigits
            maximumFractionDigits = fractionDigits
        }
        return formatter.format(value)
    }
}

/** [bytes] as [StorageSizeFormatter] writes it, in the composition's language. */
@Composable
fun storageSizeText(bytes: Long): String = StorageSizeFormatter.formatBytes(bytes, rememberFormatterWords())
