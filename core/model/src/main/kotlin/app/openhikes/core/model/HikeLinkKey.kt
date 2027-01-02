package app.openhikes.core.model

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.HexFormat

/**
 * What lets this phone, and nobody else, save and stop one shared link: 32 random bytes, written
 * as 64 lowercase hex digits.
 *
 * OpenHikes has no account a hike could be shared from, so a link is held by its key instead. The
 * link's id is worked out from the key ([linkId]) and gives nothing of it away, so whoever opens
 * the link cannot stop it, and nobody can save a hike under an id they did not make. The key is
 * sent only to the site, with the save and the stop, and never leaves this device otherwise.
 *
 * The site works the id out the same way (`src/worker/link-key.ts` in the OpenHikes Web
 * repository), and both suites pin the same key to the same id.
 */
@JvmInline
value class HikeLinkKey private constructor(val value: String) {
    /**
     * The id this key opens: the SHA-256 of the key as it is written, read as one number, whose
     * last [SharedHikeLinkId.LENGTH] digits in base 62 are the id, highest first.
     */
    val linkId: SharedHikeLinkId
        get() {
            val hash = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.US_ASCII))
            var number = BigInteger(1, hash)
            val id = CharArray(SharedHikeLinkId.LENGTH)
            for (index in id.indices.reversed()) {
                val (quotient, digit) = number.divideAndRemainder(BASE)
                id[index] = ID_DIGITS[digit.toInt()]
                number = quotient
            }
            return checkNotNull(SharedHikeLinkId.parse(String(id))) { "A key's id is always a link id" }
        }

    /** Never the key itself, which a log would otherwise keep. */
    override fun toString(): String = "HikeLinkKey(hidden)"

    companion object {
        private const val BYTES = 32
        private const val ID_DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        private val BASE = BigInteger.valueOf(ID_DIGITS.length.toLong())
        private val WRITTEN = Regex("[0-9a-f]{64}")

        /** A new key, from [random]. */
        fun make(random: SecureRandom): HikeLinkKey {
            val bytes = ByteArray(BYTES).also(random::nextBytes)
            return HikeLinkKey(HexFormat.of().formatHex(bytes))
        }

        /** [text] as a key, or `null` for anything that is not exactly one. */
        fun parse(text: String?): HikeLinkKey? = text?.takeIf(WRITTEN::matches)?.let(::HikeLinkKey)
    }
}

/** What the site answered when asked to save or stop a link. */
enum class HikeLinkAnswer {
    /** The hike is behind the link, or no longer is, as asked. */
    DONE,

    /** The link was stopped before, here or by the site's owner, and is never filled again. */
    GONE,

    /** The site refused this document or key. A refused stop does not establish that the link is gone. */
    REFUSED,

    /** The site has taken as much from this network as it does in a minute. */
    BUSY,

    /** Nothing was sent: the phone has no connection. */
    OFFLINE,

    /** Nothing was sent: Data Saver holds back requests on this metered connection. */
    DATA_SAVER,

    /** No usable answer came back, so what was asked may have happened all the same. */
    UNAVAILABLE;

    /**
     * Whether it is certain that the request never left the phone. A publisher answers these two
     * only before it sends anything; a connection lost on the way is [UNAVAILABLE].
     */
    val sentNothing: Boolean
        get() = this == OFFLINE || this == DATA_SAVER
}

/** Puts a hike's document behind a link, and takes it away. Every failure is an answer. */
interface HikeLinkPublisher {
    /**
     * Saves [document] under the id [key] opens. Asking again with the same document answers
     * [HikeLinkAnswer.DONE] while it is still there, and [HikeLinkAnswer.GONE] once it is not.
     */
    suspend fun publish(key: HikeLinkKey, document: ByteArray): HikeLinkAnswer

    /** Stops the link for good, whether or not its save has landed yet. */
    suspend fun stop(key: HikeLinkKey): HikeLinkAnswer
}
