package app.openhikes.core.common.photos

import java.security.MessageDigest

/**
 * Where a picked image came from, as read off its `content://` URI: the provider [authority], the
 * URI's decoded [pathSegments], and the Storage Access Framework [documentId] when the URI is a
 * document URI.
 */
data class PickedImageLocation(
    val scheme: String?,
    val authority: String?,
    val pathSegments: List<String>,
    val documentId: String? = null
)

/**
 * Pure-JVM rule deciding which library identity a hike photo carries, so a picked image is reused
 * only when it is provably the same asset.
 *
 * A hike holds at most one photo per identity: a repeat pick, a *Find Photos* match or a camera
 * capture mirrored to the system gallery resolves to the photo already there and can refile it
 * under a place. A row of this user's own `MediaStore`, the one source the photo picker, the media
 * documents provider, *Find Photos* and the camera mirror share, is `media:` and its decimal `_ID`
 * whichever way it arrives.
 *
 * The prefix is what keeps rows saved before this rule harmless. Those carry a bare number that may
 * have come from any provider, or a whole URI, and no new identity is ever a bare number or starts
 * with `content:`, so an old row is never mistaken for a new pick, a *Find Photos* match or a
 * mirrored capture (at worst the picture is copied once more). The identity names an asset on this
 * phone only: `MediaStore` IDs are small numbers another phone reuses for other pictures, so library
 * backups and hike archives never carry it.
 *
 * Every other source is scoped to its provider authority and hashed with SHA-256, so two apps that
 * both number their pictures from 1 never collide, and no document path, file name or URI is kept
 * as the identity. A source that offers neither a document ID nor a row ID gets no identity at all:
 * the photo is copied afresh each time rather than risk returning someone else's picture. Access
 * grants and URIs are never stored.
 */
object PhotoAssetIdentity {
    const val MEDIA_STORE_AUTHORITY = "media"
    const val PHOTO_PICKER_LOCAL_AUTHORITY = "com.android.providers.media.photopicker"
    const val MEDIA_DOCUMENTS_AUTHORITY = "com.android.providers.media.documents"
    const val DOWNLOADS_DOCUMENTS_AUTHORITY = "com.android.providers.downloads.documents"

    private const val CONTENT_SCHEME = "content"
    private const val INTERNAL_VOLUME = "internal"
    private const val MEDIA_STORE_PREFIX = "media:"
    private const val SCOPED_PREFIX = "src:"
    private const val MEDIA_ROW_SEGMENT_COUNT = 4
    private const val FILE_ROW_SEGMENT_COUNT = 3
    private const val PICKER_SEGMENT_COUNT = 5
    private const val PICKER_USER_INDEX = 1
    private const val PICKER_PROVIDER_INDEX = 2
    private const val PICKER_MEDIA_INDEX = 3
    private const val PICKER_ID_INDEX = 4
    private const val HEX_MASK = 0xFF
    private const val HEX_RADIX = 16
    private val PICKER_ROOTS = setOf("picker", "picker_get_content")
    private val MEDIA_DOCUMENT_PREFIXES = mapOf(
        MEDIA_DOCUMENTS_AUTHORITY to "image:",
        DOWNLOADS_DOCUMENTS_AUTHORITY to "msf:"
    )

    /** The identity of `MediaStore` row [id] of this user's own library, or `null` for an invalid ID. */
    fun mediaStoreImage(id: Long): String? = id.takeIf { it >= 0L }?.let { "$MEDIA_STORE_PREFIX$it" }

    /** The `MediaStore` row ID [identity] names, or `null` when it is not a [mediaStoreImage] identity. */
    fun mediaStoreRowId(identity: String): Long? =
        identity.takeIf { it.startsWith(MEDIA_STORE_PREFIX) }?.removePrefix(MEDIA_STORE_PREFIX)?.toDecimalId()

    /**
     * Resolves the identity of the image at [location] for the Android user [currentUserId].
     * [providerRowId] reads the `_id` column from the provider and is consulted only for a
     * provider that is neither `MediaStore` nor a document provider; a failed read returns `null`.
     */
    fun resolve(location: PickedImageLocation, currentUserId: Int, providerRowId: () -> String?): String? {
        val authority = location.authority?.takeIf { it.isNotBlank() }
        return when {
            location.scheme != CONTENT_SCHEME || authority == null -> null
            authority == MEDIA_STORE_AUTHORITY -> resolveMediaStore(location.pathSegments, currentUserId)
            location.documentId != null -> resolveDocument(authority, location.documentId)
            else -> providerRowId()?.takeIf { it.isNotBlank() }?.let { scoped("row", authority, it) }
        }
    }

    private fun resolveMediaStore(segments: List<String>, currentUserId: Int): String? {
        val root = segments.firstOrNull() ?: return null
        return if (root in PICKER_ROOTS) {
            resolvePicker(segments, currentUserId)
        } else if (root == INTERNAL_VOLUME) {
            null
        } else {
            val id = when {
                segments.size == MEDIA_ROW_SEGMENT_COUNT && segments[1] == "images" && segments[2] == "media" ->
                    segments.last()
                segments.size == FILE_ROW_SEGMENT_COUNT && (segments[1] == "file" || segments[1] == "downloads") ->
                    segments.last()
                else -> null
            }
            id?.toDecimalId()?.let(::mediaStoreImage)
        }
    }

    private fun resolvePicker(segments: List<String>, currentUserId: Int): String? {
        val wellFormed = segments.size == PICKER_SEGMENT_COUNT &&
            segments[PICKER_MEDIA_INDEX] == "media" &&
            segments[PICKER_ID_INDEX].isNotBlank()
        if (!wellFormed) return null
        val user = segments[PICKER_USER_INDEX]
        val provider = segments[PICKER_PROVIDER_INDEX]
        val id = segments[PICKER_ID_INDEX]
        val localId = id.toDecimalId()
        return if (provider == PHOTO_PICKER_LOCAL_AUTHORITY && user == currentUserId.toString() && localId != null) {
            mediaStoreImage(localId)
        } else {
            scoped("picker", provider, "$user/$id")
        }
    }

    private fun resolveDocument(authority: String, documentId: String): String? {
        if (documentId.isBlank()) return null
        val mediaPrefix = MEDIA_DOCUMENT_PREFIXES[authority]
        val mediaId = mediaPrefix?.let { prefix ->
            documentId.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.toDecimalId()
        }
        return if (mediaId != null) mediaStoreImage(mediaId) else scoped("doc", authority, documentId)
    }

    /** ASCII digits only: `toLongOrNull` would also read other scripts' digits as a row ID. */
    private fun String.toDecimalId(): Long? = takeIf { it.isNotEmpty() && it.all(::isAsciiDigit) }?.toLongOrNull()

    private fun isAsciiDigit(char: Char): Boolean = char in '0'..'9'

    private fun scoped(kind: String, authority: String, value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$kind\u0000$authority\u0000$value".toByteArray(Charsets.UTF_8))
        return SCOPED_PREFIX +
            digest.joinToString("") { (it.toInt() and HEX_MASK).toString(HEX_RADIX).padStart(2, '0') }
    }
}
