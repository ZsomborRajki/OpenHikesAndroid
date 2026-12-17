package app.openhikes.core.common.photos

/**
 * The XMP packet a shared Commons copy carries its [PhotoCreditNotice] in: the notice as the
 * copyright (`dc:rights`), the author as the creator (`dc:creator`), and the license's link as its
 * web statement (`xmpRights:WebStatement`).
 *
 * EXIF's artist and copyright fields hold ASCII only, so a name such as Zsófia or one in Hebrew
 * script can only be written whole here. Every character outside printable ASCII goes as an XML
 * character reference (`&#x5D3;`), so the packet survives any writer that stores it as ASCII
 * bytes and reads back as the exact text.
 */
object PhotoCreditXmp {
    fun packet(notice: PhotoCreditNotice): String = buildString {
        append("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">")
        append("<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">")
        append("<rdf:Description rdf:about=\"\"")
        append(" xmlns:dc=\"http://purl.org/dc/elements/1.1/\"")
        append(" xmlns:xmpRights=\"http://ns.adobe.com/xap/1.0/rights/\">")
        notice.author?.let { author ->
            append("<dc:creator><rdf:Seq><rdf:li>").append(escaped(author)).append("</rdf:li></rdf:Seq></dc:creator>")
        }
        append("<dc:rights><rdf:Alt><rdf:li xml:lang=\"x-default\">")
        append(escaped(notice.text))
        append("</rdf:li></rdf:Alt></dc:rights>")
        notice.licenseUrl?.let { url ->
            append("<xmpRights:WebStatement>").append(escaped(url)).append("</xmpRights:WebStatement>")
        }
        append("</rdf:Description></rdf:RDF></x:xmpmeta>")
    }

    /**
     * [text] as XML character data in printable ASCII. A code point XML 1.0 can't hold at all,
     * even as a reference (a lone surrogate, U+FFFE, a control character other than a tab or a
     * line break), goes as U+FFFD, so one stray character can't make the whole packet unreadable.
     */
    fun escaped(text: String): String = buildString(text.length) {
        text.codePoints().forEach { codePoint ->
            when (codePoint) {
                '&'.code -> append("&amp;")
                '<'.code -> append("&lt;")
                '>'.code -> append("&gt;")
                '"'.code -> append("&quot;")
                in PRINTABLE_ASCII -> appendCodePoint(codePoint)
                else -> append("&#x")
                    .append(Integer.toHexString(codePoint.takeIf(::isXmlCharacter) ?: REPLACEMENT).uppercase())
                    .append(';')
            }
        }
    }

    /** XML 1.0's `Char` production. */
    private fun isXmlCharacter(codePoint: Int): Boolean = codePoint == TAB ||
        codePoint == LINE_FEED ||
        codePoint == CARRIAGE_RETURN ||
        codePoint in BELOW_SURROGATES ||
        codePoint in ABOVE_SURROGATES ||
        codePoint in SUPPLEMENTARY_PLANES

    private val PRINTABLE_ASCII = 0x20..0x7E
    private const val TAB = 0x9
    private const val LINE_FEED = 0xA
    private const val CARRIAGE_RETURN = 0xD
    private const val REPLACEMENT = 0xFFFD
    private val BELOW_SURROGATES = 0x20..0xD7FF
    private val ABOVE_SURROGATES = 0xE000..0xFFFD
    private val SUPPLEMENTARY_PLANES = 0x10000..0x10FFFF
}
