package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.math.BigInteger
import java.util.Locale
import kotlin.random.Random
import org.junit.Test

class NameNumbersTest {
    @Test
    fun numbersCompareByValueWhateverTheirLength() {
        val ascending = listOf(
            "0", "1", "2", "9", "10", "11", "99", "100", "12345678", "99999999", "100000000", "999999999",
            "1000000000", Int.MAX_VALUE.toString(), "2147483648", Long.MAX_VALUE.toString(), "9223372036854775808",
            "9".repeat(17), "9".repeat(18), "1" + "0".repeat(18), "9".repeat(400), "1" + "0".repeat(400)
        ).sortedBy(::BigInteger)

        assertThat(ascending.shuffled(Random(SEED)).sortedBy { NameNumbers.key(it) })
            .containsExactlyElementsIn(ascending).inOrder()
    }

    @Test
    fun leadingZerosDoNotCount() {
        assertThat(NameNumbers.key("Stage 02")).isEqualTo(NameNumbers.key("Stage 2"))
        assertThat(NameNumbers.key("Stage 000")).isEqualTo(NameNumbers.key("Stage 0"))
        assertThat(NameNumbers.key("Stage 010")).isGreaterThan(NameNumbers.key("Stage 9"))
    }

    @Test
    fun digitsOfOtherScriptsCountAsTheirValue() {
        val twelve = NameNumbers.key("Stage 12")

        // Arabic-Indic, Devanagari, Thai, full-width, and Adlam, whose digits take two chars each.
        listOf("١٢", "१२", "๑๒", "１２", "\uD83A\uDD51\uD83A\uDD52", "1٢").forEach { digits ->
            assertWithMessage(digits).that(NameNumbers.key("Stage $digits")).isEqualTo(twelve)
        }
    }

    @Test
    fun aSignAfterANumberIsNotOneOfItsDigits() {
        val ascending = listOf(
            "Stage 2",
            "Stage 2½",
            "Stage 2️⃣½ 5",
            "Stage 2½ 7¼",
            "Stage 3",
            "Stage 3²",
            "Stage 4",
            "Stage 10",
            "Stage 10½",
            "Stage 11",
            "Stage 20"
        )

        assertThat(ascending.shuffled(Random(SEED)).sortedBy(::foldedKey))
            .containsExactlyElementsIn(ascending).inOrder()
    }

    @Test
    fun numbersFoldedOutOfSignsCompareByValueToo() {
        assertThat(foldedKey("Stage ⑩")).isEqualTo(foldedKey("Stage 10"))
        assertThat(foldedKey("Stage 1️⃣0️⃣")).isEqualTo(foldedKey("Stage 10"))
    }

    @Test
    fun aSignCountsAsItsNumberWithoutFolding() {
        assertThat(NameNumbers.key("Stage ⑩")).isEqualTo(NameNumbers.key("Stage 10"))
        assertThat(NameNumbers.key("Stage 2½")).isEqualTo(foldedKey("stage 2½").replace("stage", "Stage"))
    }

    /** A name from a catalog or a file can be this long: one call or one copy per sign would not end. */
    @Test
    fun aNameOfVeryManySignsIsReadInOnePass() {
        val signs = 50_000

        assertThat(foldedKey("district " + "1½".repeat(signs)) == "district " + "1111⁄12".repeat(signs)).isTrue()
    }

    @Test
    fun aNameWithoutDigitsIsItsOwnKey() {
        listOf("", "Alpine Way", "Écrins", "高尾山", "Ⅳ", "a-b_c", "\uD83C\uDFD4").forEach { name ->
            assertThat(NameNumbers.key(name)).isEqualTo(name)
        }
    }

    /**
     * Holds the keys to an order worked out the slow way, from each name's letters and [BigInteger]s.
     */
    @Test
    fun generatedNamesSortByTheirValues() {
        val random = Random(SEED)
        val names = List(GENERATED_NAMES) {
            "x" + List(random.nextInt(MAXIMUM_PIECES)) { PIECES.random(random) }.joinToString("")
        }
        val keyed = names.map { Triple(it, foldedKey(it), tokens(it)) }

        for ((first, firstKey, firstTokens) in keyed) {
            for ((second, secondKey, secondTokens) in keyed) {
                assertWithMessage("“$first” against “$second”")
                    .that(Integer.signum(firstKey.compareTo(secondKey)))
                    .isEqualTo(Integer.signum(compareTokens(firstTokens, secondTokens)))
            }
        }
    }

    private fun foldedKey(name: String): String = NameNumbers.key(name) { NameOrder.fold(it, Locale.ROOT) }

    /** A name's numbers ([BigInteger]) and folded chars, with each of [SIGNS] read on its own. */
    private fun tokens(name: String): List<Any> = name
        .split(Regex("(?=[$SIGNS])|(?<=[$SIGNS])"))
        .flatMap { foldedTokens(NameOrder.fold(it, Locale.ROOT)) }

    private fun foldedTokens(folded: String): List<Any> = buildList {
        var index = 0
        while (index < folded.length) {
            var value: BigInteger? = null
            while (index < folded.length && Character.isDigit(folded.codePointAt(index))) {
                val digit = Character.digit(folded.codePointAt(index), 10).toLong()
                value = (value ?: BigInteger.ZERO) * BigInteger.TEN + BigInteger.valueOf(digit)
                index += Character.charCount(folded.codePointAt(index))
            }
            add(value ?: folded[index++])
        }
    }

    /** Numbers by value, letters by code, and a number against a letter as the digit it starts with. */
    private fun compareTokens(first: List<Any>, second: List<Any>): Int = first.zip(second).map { (left, right) ->
        when {
            left is BigInteger && right is BigInteger -> left.compareTo(right)
            else -> charOf(left).compareTo(charOf(right))
        }
    }.firstOrNull { it != 0 } ?: first.size.compareTo(second.size)

    private fun charOf(token: Any): Char = token as? Char ?: '0'

    private companion object {
        const val SEED = 593
        const val GENERATED_NAMES = 400
        const val MAXIMUM_PIECES = 7
        const val SIGNS = "½²⑩"

        val PIECES = listOf(
            "0", "00", "1", "2", "9", "10", "123456789", "99999999999999999999", "٢", "٠", "१", "９",
            "\uD83A\uDD52", " ", "-", ".", "/", ":", "a", "A", "é", "e\u0301", "É", "z", "ж", "ع", "高", "\uD83C\uDFD4",
            "\uD83A", "Stage ", "½", "²", "⑩", "2\uFE0F\u20E3", "\u20E3"
        )
    }
}
