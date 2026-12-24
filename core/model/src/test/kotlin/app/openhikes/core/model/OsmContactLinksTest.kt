package app.openhikes.core.model

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Where a tap on a place's phone number or website leads. The tags are free text from strangers, so
 * half of this is what must not become a link.
 */
class OsmContactLinksTest {
    @Test
    fun aPhoneTagDialsItsFirstNumber() = assertDials(
        "+49 8652 4350" to "tel:+4986524350",
        "+49 8652 4350;+49 171 1234567" to "tel:+4986524350",
        "+49 8652 4350; +49 171 1234567" to "tel:+4986524350",
        ";+49 8652 4350" to "tel:+4986524350",
        "yes;+49 8652 4350" to "tel:+4986524350",
        "112;140" to "tel:112",
        // Lists written with something other than the semicolon.
        "+49 8652 4350, +49 171 1234567" to "tel:+4986524350",
        "+49 8652 4350 / +49 171 1234567" to "tel:+4986524350",
        "+49 8652 4350\n+49 171 1234567" to "tel:+4986524350",
        "08652 4350, +49 171 1234567" to "tel:086524350",
        "08652 4350\n+49 171 1234567" to "tel:086524350",
        "08652/4350" to "tel:086524350",
        "+41 79 123'45'67" to "tel:+41791234567",
        "+49\u00A08652\u20134350" to "tel:+4986524350",
        "(+49) 8652 4350" to "tel:+4986524350",
        // The prefix for calls abroad is no part of the longest number.
        "0049 30 12345678901" to "tel:00493012345678901"
    )

    @Test
    fun aBracketedZeroIsDroppedAfterACountryCodeThatIsDialedWithoutIt() = assertDials(
        "+43 (0)5412 66200" to "tel:+43541266200",
        "+49 (0)8652 4350" to "tel:+4986524350",
        "+44(0)20 7946 0018" to "tel:+442079460018",
        "+43 [0] 5412 66200" to "tel:+43541266200",
        "0049 (0)8652 4350" to "tel:004986524350",
        "+39 (0)471 123456" to "tel:+390471123456",
        "0039 (0)471 123456" to "tel:00390471123456",
        "+378 (0)549 882914" to "tel:+3780549882914",
        "+225 (0)7 07 12 34 56" to "tel:+2250707123456",
        // No country code: the zero is dialed.
        "(0)8652 4350" to "tel:086524350"
    )

    @Test
    fun anExtensionOrAWordIsNotDialedWithTheNumber() = assertDials(
        "+49 8652 4350 ext. 12" to "tel:+4986524350",
        "+49 8652 4350 x12" to "tel:+4986524350",
        "+49 8652 4350 #12" to "tel:+4986524350",
        "+49 8652 4350, ext. 12" to "tel:+4986524350",
        "08652 4350+12" to "tel:086524350",
        "Tel. +49 8652 4350 (hut)" to "tel:+4986524350",
        "24/7 +49 8652 4350" to "tel:+4986524350",
        "24/7, +49 8652 4350" to "tel:+4986524350",
        "Room 101, +49 8652 4350" to "tel:+4986524350",
        "01.05.2024 +49 8652 4350" to "tel:+4986524350"
    )

    @Test
    fun digitsOfAnotherScriptAreDialedAsAsciiAndOtherNumeralsAreNotDialed() = assertDials(
        "+٩٦٢ ٣ ٢١٥ ٦٠٢٠" to "tel:+96232156020",
        "＋８１－２６３－９５－２００１" to "tel:+81263952001",
        "＋４９（０）８６５２ ４３５０" to "tel:+4986524350",
        "+49 8652 4350²" to "tel:+4986524350",
        "+49 8652 4350 ½" to "tel:+4986524350"
    )

    @Test
    fun aPhoneTagWithNoWholeNumberInItIsNoLink() = assertDialsNothing(
        "yes", "", ";", "+", "+49", "12", "½²³", "٫", "Hut 2: ask inside",
        // Cut short by its words.
        "1-800-HIKING", "+49 8652 HUT",
        // A comma can also stand inside a number.
        "08652, 4350", "112, 140",
        // Two numbers run together.
        "+49 8652 4350 / 0171 1234567", "0049 8652 4350 / 0171 1234567"
    )

    /** The keys that make a phone do something by itself never reach the dialer. */
    @Test
    fun aDialCodeIsNoLink() = assertDialsNothing(
        "*#06#",
        "*#*#4636#*#*",
        "**21*4986524350#",
        "#31#08652 4350",
        "#31#+49 8652 4350",
        // A short code whose star is part of it.
        "*3639",
        "*1234567#"
    )

    @Test
    fun aWebsiteTagOpensItsFirstPage() = assertOpens(
        "https://hut.example" to "https://hut.example",
        "https://hut.example;https://alpenverein.example" to "https://hut.example",
        "https://hut.example; https://alpenverein.example" to "https://hut.example",
        "https://hut.example ;HTTPS://alpenverein.example" to "https://hut.example",
        "https://hut.example;www.alpenverein.example" to "https://hut.example",
        "yes;https://hut.example" to "https://hut.example",
        "https://x.example/a;b=1" to "https://x.example/a;b=1",
        "https://hut.example/route;https:format=pdf" to "https://hut.example/route;https:format=pdf",
        // Lists written with something other than the semicolon.
        "https://hut.example/en, https://alpenverein.example" to "https://hut.example/en",
        "https://hut.example/en https://alpenverein.example" to "https://hut.example/en",
        "https://hut.example/en\nhttps://alpenverein.example" to "https://hut.example/en",
        "https://hütte.example:8080/zimmer?bett=2#preise" to "https://hütte.example:8080/zimmer?bett=2#preise",
        // Android looks for a browser by the scheme as it is written.
        "HTTP://hut.example/a" to "http://hut.example/a"
    )

    @Test
    fun aWebsiteTagThatNamesNoWebPageIsNoLink() = assertOpens(
        "yes" to null,
        "" to null,
        ";" to null,
        "www.hut.example" to null,
        "httpfoo://hut.example" to null,
        "javascript:alert(1)" to null,
        "intent://hut.example#Intent;scheme=https;end" to null,
        "tel:+4986524350" to null,
        "https:" to null,
        "https://" to null,
        "https:///hut" to null,
        "https://hut.example;alpenverein.example" to null,
        "https://hut.example@elsewhere.example" to null
    )

    private fun assertDials(vararg cases: Pair<String, String?>) = assertLinks(OsmContactLinks::dialLink, cases)

    private fun assertDialsNothing(vararg tags: String) =
        assertLinks(OsmContactLinks::dialLink, tags.map { it to null }.toTypedArray())

    private fun assertOpens(vararg cases: Pair<String, String?>) = assertLinks(OsmContactLinks::webPage, cases)

    private fun assertLinks(link: (String) -> String?, cases: Array<out Pair<String, String?>>) {
        for ((tag, expected) in cases) {
            assertWithMessage("the link of “%s”", tag).that(link(tag)).isEqualTo(expected)
        }
    }
}
