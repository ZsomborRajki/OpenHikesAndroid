package app.openhikes.buildlogic

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64

/**
 * The certificates the minified release journey's closed network serves the app's hosts with,
 * made new for each build and never kept in the repository.
 *
 * - [anchor] is a certificate authority's certificate. Only the `benchmarkRelease` build type
 *   trusts it, and only for [HOSTS] (see `releaseJourneyTrust` in [ReleaseJourneyConventionPlugin]).
 *   Its private key signs [server] and is then dropped: it is never written anywhere, so nothing
 *   can sign another certificate with it.
 * - [server] is the certificate the journey's server shows, for [HOSTS] alone, signed by [anchor].
 *   Its private key, [serverKeyPkcs8], goes into the test APK only.
 *
 * Neither ever reaches a build that ships: `:app`'s `GooglePlayRecordTest` fails when the release
 * manifest names a network security config, and the release workflow's bundle check fails a bundle
 * holding a file with [ANCHOR_NAME] in it.
 */
internal class ReleaseJourneyCertificates private constructor(
    val anchor: ByteArray,
    val server: ByteArray,
    val serverKeyPkcs8: ByteArray
) {
    /** The server's certificate and then the anchor's, as PEM, the order a TLS server sends them. */
    val serverChainPem: String
        get() = pem(server) + pem(anchor)

    companion object {
        /**
         * The hosts the journey's server answers for, and the only ones the release-like build
         * trusts [anchor] for: the tile server (its manifest and vector tiles) and Open-Meteo (the
         * forecast). `:releasetest` keeps its own copy (`ServedHosts`), checked against the
         * certificate when the journey starts.
         */
        val HOSTS: List<String> = listOf("tiles.openhikes.app", "api.open-meteo.com")

        /** In the anchor's subject, so a check can find the anchor in a bundle by its bytes. */
        const val ANCHOR_NAME = "OpenHikes release journey test anchor (never in a release)"

        private const val SERVER_NAME = "OpenHikes release journey test server"
        private val VALIDITY: Duration = Duration.ofDays(730)

        // Room for a device clock a little behind the build machine's.
        private val BACKDATE: Duration = Duration.ofDays(1)

        fun make(
            hosts: List<String> = HOSTS,
            now: Instant = Instant.now(),
            random: SecureRandom = SecureRandom()
        ): ReleaseJourneyCertificates {
            require(hosts.isNotEmpty() && hosts.all(::isHostName)) { "Not host names: $hosts" }
            val notBefore = now.minus(BACKDATE)
            val notAfter = now.plus(VALIDITY)
            val anchorKeys = newKeyPair(random)
            val serverKeys = newKeyPair(random)
            val anchorName = Der.name(ANCHOR_NAME)
            val anchor = Der.certificate(
                serial = serial(random),
                issuer = anchorName,
                subject = anchorName,
                notBefore = notBefore,
                notAfter = notAfter,
                subjectKey = anchorKeys.public,
                issuerKey = anchorKeys.public,
                extensions = listOf(
                    Der.extension(
                        Der.BASIC_CONSTRAINTS,
                        critical = true,
                        Der.sequence(Der.boolean(true), Der.integer(0))
                    ),
                    // keyCertSign and cRLSign: bits 5 and 6, so one unused bit.
                    Der.extension(Der.KEY_USAGE, critical = true, Der.bitString(byteArrayOf(0x06), unusedBits = 1))
                ),
                signer = anchorKeys.private
            )
            val server = Der.certificate(
                serial = serial(random),
                issuer = anchorName,
                subject = Der.name(SERVER_NAME),
                notBefore = notBefore,
                notAfter = notAfter,
                subjectKey = serverKeys.public,
                issuerKey = anchorKeys.public,
                extensions = listOf(
                    Der.extension(Der.BASIC_CONSTRAINTS, critical = true, Der.sequence()),
                    // digitalSignature: bit 0, so seven unused bits.
                    Der.extension(
                        Der.KEY_USAGE,
                        critical = true,
                        Der.bitString(byteArrayOf(0x80.toByte()), unusedBits = 7)
                    ),
                    Der.extension(Der.EXTENDED_KEY_USAGE, critical = false, Der.sequence(Der.oid(Der.SERVER_AUTH))),
                    Der.extension(
                        Der.SUBJECT_ALT_NAME,
                        critical = false,
                        Der.sequence(*hosts.map(Der::dnsName).toTypedArray())
                    )
                ),
                signer = anchorKeys.private
            )
            return ReleaseJourneyCertificates(
                anchor = anchor,
                server = server,
                serverKeyPkcs8 = serverKeys.private.encoded
            )
        }

        private fun newKeyPair(random: SecureRandom): KeyPair = KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"), random)
            generateKeyPair()
        }

        // A positive serial of at most 20 bytes, as RFC 5280 asks.
        private fun serial(random: SecureRandom): BigInteger = BigInteger(SERIAL_BITS, random).setBit(SERIAL_BITS - 1)

        private const val SERIAL_BITS = 127

        private fun isHostName(host: String): Boolean = host.isNotEmpty() &&
            host.split('.').all { label ->
                label.isNotEmpty() && label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
            }

        fun pem(der: ByteArray): String = buildString {
            append("-----BEGIN CERTIFICATE-----\n")
            Base64.getEncoder().encodeToString(der).chunked(PEM_LINE).forEach { append(it).append('\n') }
            append("-----END CERTIFICATE-----\n")
        }

        private const val PEM_LINE = 64
    }
}

/** Just enough DER (ITU-T X.690) to write an X.509 v3 certificate signed with ECDSA over SHA-256. */
internal object Der {
    const val BASIC_CONSTRAINTS = "2.5.29.19"
    const val KEY_USAGE = "2.5.29.15"
    const val EXTENDED_KEY_USAGE = "2.5.29.37"
    const val SUBJECT_ALT_NAME = "2.5.29.17"
    const val SUBJECT_KEY_IDENTIFIER = "2.5.29.14"
    const val AUTHORITY_KEY_IDENTIFIER = "2.5.29.35"
    const val SERVER_AUTH = "1.3.6.1.5.5.7.3.1"
    private const val COMMON_NAME = "2.5.4.3"
    private const val ECDSA_WITH_SHA256 = "1.2.840.10045.4.3.2"

    private const val TAG_BOOLEAN = 0x01
    private const val TAG_INTEGER = 0x02
    private const val TAG_BIT_STRING = 0x03
    private const val TAG_OCTET_STRING = 0x04
    private const val TAG_OID = 0x06
    private const val TAG_UTF8_STRING = 0x0C
    private const val TAG_UTC_TIME = 0x17
    private const val TAG_GENERALIZED_TIME = 0x18
    private const val TAG_SEQUENCE = 0x30
    private const val TAG_SET = 0x31
    private const val TAG_EXPLICIT = 0xA0
    private const val TAG_DNS_NAME = 0x82
    private const val TAG_KEY_IDENTIFIER = 0x80
    private const val X509_V3 = 2
    private const val LAST_UTC_TIME_YEAR = 2049

    private val UTC_TIME = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)
    private val GENERALIZED_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)

    @Suppress("LongParameterList")
    fun certificate(
        serial: BigInteger,
        issuer: ByteArray,
        subject: ByteArray,
        notBefore: Instant,
        notAfter: Instant,
        subjectKey: PublicKey,
        issuerKey: PublicKey,
        extensions: List<ByteArray>,
        signer: PrivateKey
    ): ByteArray {
        val algorithm = sequence(oid(ECDSA_WITH_SHA256))
        val identifiers = listOf(
            extension(SUBJECT_KEY_IDENTIFIER, critical = false, octetString(keyIdentifier(subjectKey))),
            extension(
                AUTHORITY_KEY_IDENTIFIER,
                critical = false,
                sequence(tlv(TAG_KEY_IDENTIFIER, keyIdentifier(issuerKey)))
            )
        )
        val toBeSigned = sequence(
            tlv(TAG_EXPLICIT, integer(X509_V3)),
            integer(serial),
            algorithm,
            issuer,
            sequence(time(notBefore), time(notAfter)),
            subject,
            subjectKey.encoded,
            tlv(TAG_EXPLICIT or 3, sequence(*(extensions + identifiers).toTypedArray()))
        )
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(signer)
            update(toBeSigned)
            sign()
        }
        return sequence(toBeSigned, algorithm, bitString(signature))
    }

    fun name(commonName: String): ByteArray = sequence(set(sequence(oid(COMMON_NAME), utf8(commonName))))

    fun extension(oid: String, critical: Boolean, value: ByteArray): ByteArray = if (critical) {
        sequence(oid(oid), boolean(true), octetString(value))
    } else {
        sequence(oid(oid), octetString(value))
    }

    fun dnsName(host: String): ByteArray = tlv(TAG_DNS_NAME, host.toByteArray(Charsets.US_ASCII))

    fun sequence(vararg parts: ByteArray): ByteArray = tlv(TAG_SEQUENCE, concat(parts))

    fun set(vararg parts: ByteArray): ByteArray = tlv(TAG_SET, concat(parts))

    fun boolean(value: Boolean): ByteArray = tlv(TAG_BOOLEAN, byteArrayOf(if (value) 0xFF.toByte() else 0))

    fun integer(value: Int): ByteArray = integer(BigInteger.valueOf(value.toLong()))

    fun integer(value: BigInteger): ByteArray = tlv(TAG_INTEGER, value.toByteArray())

    fun bitString(bytes: ByteArray, unusedBits: Int = 0): ByteArray =
        tlv(TAG_BIT_STRING, byteArrayOf(unusedBits.toByte()) + bytes)

    fun octetString(bytes: ByteArray): ByteArray = tlv(TAG_OCTET_STRING, bytes)

    fun utf8(text: String): ByteArray = tlv(TAG_UTF8_STRING, text.toByteArray(Charsets.UTF_8))

    fun oid(dotted: String): ByteArray {
        val arcs = dotted.split('.').map(String::toLong)
        val body = ByteArrayOutputStream()
        writeBase128(body, arcs[0] * OID_FIRST_ARC_FACTOR + arcs[1])
        arcs.drop(2).forEach { writeBase128(body, it) }
        return tlv(TAG_OID, body.toByteArray())
    }

    // Dates up to 2049 are UTCTime and later ones GeneralizedTime, as RFC 5280 asks.
    private fun time(instant: Instant): ByteArray = if (instant.atZone(ZoneOffset.UTC).year <= LAST_UTC_TIME_YEAR) {
        tlv(TAG_UTC_TIME, UTC_TIME.format(instant).toByteArray(Charsets.US_ASCII))
    } else {
        tlv(TAG_GENERALIZED_TIME, GENERALIZED_TIME.format(instant).toByteArray(Charsets.US_ASCII))
    }

    // A hash of the whole key, one of the ways RFC 7093 allows: it only has to tell keys apart.
    private fun keyIdentifier(key: PublicKey): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(key.encoded).copyOf(KEY_IDENTIFIER_BYTES)

    private const val KEY_IDENTIFIER_BYTES = 20
    private const val OID_FIRST_ARC_FACTOR = 40L
    private const val SEVEN_BITS = 7
    private const val LOW_SEVEN_BITS = 0x7F
    private const val MORE_FOLLOWS = 0x80
    private const val SHORT_LENGTH_LIMIT = 0x80
    private const val BYTE_BITS = 8
    private const val BYTE_MASK = 0xFF

    private fun writeBase128(out: ByteArrayOutputStream, value: Long) {
        val groups = ArrayDeque<Int>()
        var rest = value
        do {
            groups.addFirst((rest and LOW_SEVEN_BITS.toLong()).toInt())
            rest = rest ushr SEVEN_BITS
        } while (rest > 0)
        groups.forEachIndexed { index, group ->
            out.write(if (index < groups.size - 1) group or MORE_FOLLOWS else group)
        }
    }

    fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val length = content.size
        if (length < SHORT_LENGTH_LIMIT) {
            out.write(length)
        } else {
            val lengthBytes = generateSequence(length) { it ushr BYTE_BITS }.takeWhile { it > 0 }
                .map { it and BYTE_MASK }
                .toList()
                .asReversed()
            out.write(SHORT_LENGTH_LIMIT or lengthBytes.size)
            lengthBytes.forEach(out::write)
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun concat(parts: Array<out ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach(out::write)
        return out.toByteArray()
    }
}
