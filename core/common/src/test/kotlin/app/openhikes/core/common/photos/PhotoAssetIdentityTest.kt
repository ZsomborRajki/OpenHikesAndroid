package app.openhikes.core.common.photos

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PhotoAssetIdentityTest {
    @Test
    fun sameLocalMediaStoreItemResolvesAlikeFromPickerDocumentsFindPhotosAndMirror() {
        val viaPicker = resolve("media", "picker", "0", PhotoAssetIdentity.PHOTO_PICKER_LOCAL_AUTHORITY, "media", "42")
        val viaPickerGetContent =
            resolve("media", "picker_get_content", "0", PhotoAssetIdentity.PHOTO_PICKER_LOCAL_AUTHORITY, "media", "42")
        val viaMediaStore = resolve("media", "external", "images", "media", "42")
        val viaPrimaryVolume = resolve("media", "external_primary", "images", "media", "42")
        val viaFiles = resolve("media", "external", "file", "42")
        val viaMediaDocuments = resolveDocument(PhotoAssetIdentity.MEDIA_DOCUMENTS_AUTHORITY, "image:42")
        val viaDownloads = resolveDocument(PhotoAssetIdentity.DOWNLOADS_DOCUMENTS_AUTHORITY, "msf:42")

        assertThat(
            setOf(
                viaPicker,
                viaPickerGetContent,
                viaMediaStore,
                viaPrimaryVolume,
                viaFiles,
                viaMediaDocuments,
                viaDownloads
            )
        ).containsExactly(PhotoAssetIdentity.mediaStoreImage(42L))
        assertThat(PhotoAssetIdentity.mediaStoreImage(42L)).isEqualTo("media:42")
    }

    @Test
    fun collidingNumericIdsFromDifferentProvidersStayDistinct() {
        val alps = resolve("alps.example", "pictures", "7", rowId = "7")
        val lakes = resolve("lakes.example", "pictures", "7", rowId = "7")
        val mediaStore = resolve("media", "external", "images", "media", "7")

        assertThat(alps).isNotNull()
        assertThat(lakes).isNotNull()
        assertThat(setOf(alps, lakes, mediaStore)).hasSize(3)
        assertThat(alps).isEqualTo(resolve("alps.example", "pictures", "7", rowId = "7"))
    }

    @Test
    fun providerWithoutRowIdOrDocumentIdHasNoIdentity() {
        assertThat(resolve("alps.example", "pictures", "7", rowId = null)).isNull()
        assertThat(resolve("alps.example", "pictures", "7", rowId = " ")).isNull()
    }

    @Test
    fun documentIdsAreScopedToTheirProviderAndNeverStoredInTheClear() {
        val local = resolveDocument("com.android.externalstorage.documents", "primary:DCIM/Camera/IMG_7.jpg")
        val cloud = resolveDocument("cloud.example.documents", "primary:DCIM/Camera/IMG_7.jpg")
        val videoDocument = resolveDocument(PhotoAssetIdentity.MEDIA_DOCUMENTS_AUTHORITY, "video:7")

        assertThat(local).isNotEqualTo(cloud)
        assertThat(local).doesNotContain("DCIM")
        assertThat(local).matches("src:[0-9a-f]{64}")
        assertThat(videoDocument).isNotEqualTo(PhotoAssetIdentity.mediaStoreImage(7L))
    }

    @Test
    fun pickerItemsFromCloudProvidersOrOtherProfilesAreNotLocalMediaStoreRows() {
        val localPicker = PhotoAssetIdentity.PHOTO_PICKER_LOCAL_AUTHORITY
        val local = resolve("media", "picker", "0", localPicker, "media", "7")
        val workProfile = resolve("media", "picker", "10", localPicker, "media", "7")
        val cloud = resolve("media", "picker", "0", "cloud.example.picker", "media", "7")

        assertThat(local).isEqualTo("media:7")
        assertThat(setOf(local, workProfile, cloud)).hasSize(3)
        assertThat(workProfile).startsWith("src:")
        assertThat(cloud).startsWith("src:")
        assertThat(
            PhotoAssetIdentity.resolve(
                PickedImageLocation(
                    "content",
                    "media",
                    listOf("picker", "10", PhotoAssetIdentity.PHOTO_PICKER_LOCAL_AUTHORITY, "media", "7")
                ),
                currentUserId = 10
            ) { null }
        ).isEqualTo("media:7")
    }

    @Test
    fun unrecognizedSourcesHaveNoIdentityAndNeverQueryMediaStore() {
        var queried = false
        val query = {
            queried = true
            "7"
        }

        assertThat(resolveWith("media", listOf("internal", "images", "media", "7"), query)).isNull()
        assertThat(resolveWith("media", listOf("external", "audio", "media", "7"), query)).isNull()
        assertThat(resolveWith("media", listOf("external", "images", "media", "seven"), query)).isNull()
        assertThat(PhotoAssetIdentity.resolve(PickedImageLocation("file", null, listOf("7")), 0, query)).isNull()
        assertThat(PhotoAssetIdentity.resolve(PickedImageLocation("content", "", listOf("7")), 0, query)).isNull()
        assertThat(queried).isFalse()
    }

    @Test
    fun noIdentityCanMatchAKeySavedBeforeTheRule() {
        // Rows saved before this rule hold a bare number from any provider, or a whole URI.
        val legacyKeys = setOf("7", "content://media/external/images/media/7")
        val current = listOf(
            resolve("media", "external", "images", "media", "7"),
            resolve("media", "picker", "0", PhotoAssetIdentity.PHOTO_PICKER_LOCAL_AUTHORITY, "media", "7"),
            resolveDocument(PhotoAssetIdentity.MEDIA_DOCUMENTS_AUTHORITY, "image:7"),
            resolve("alps.example", "pictures", "7", rowId = "7"),
            PhotoAssetIdentity.mediaStoreImage(7L)
        )

        assertThat(current).containsNoneIn(legacyKeys)
        assertThat(PhotoAssetIdentity.mediaStoreRowId("7")).isNull()
    }

    @Test
    fun mediaStoreRowIdReadsBackOnlyMediaStoreIdentities() {
        assertThat(PhotoAssetIdentity.mediaStoreRowId(PhotoAssetIdentity.mediaStoreImage(42L)!!)).isEqualTo(42L)
        assertThat(PhotoAssetIdentity.mediaStoreRowId(resolve("alps.example", "pictures", "7", rowId = "7")!!))
            .isNull()
        assertThat(PhotoAssetIdentity.mediaStoreRowId("media:")).isNull()
        assertThat(PhotoAssetIdentity.mediaStoreRowId("media:-1")).isNull()
        assertThat(PhotoAssetIdentity.mediaStoreRowId("media:99999999999999999999")).isNull()
    }

    @Test
    fun hostileOrOversizedIdsNeverPassForALocalRow() {
        val localPicker = PhotoAssetIdentity.PHOTO_PICKER_LOCAL_AUTHORITY
        val nonAsciiDigit = "\u0667" // ARABIC-INDIC DIGIT SEVEN
        val oversized = "9".repeat(40)

        assertThat(resolve("media", "external", "images", "media", nonAsciiDigit)).isNull()
        assertThat(resolve("media", "external", "images", "media", oversized)).isNull()
        assertThat(resolve("media", "picker", "0", localPicker, "media", nonAsciiDigit)).startsWith("src:")
        assertThat(resolve("media", "picker", "0", localPicker, "media", oversized)).startsWith("src:")
        assertThat(resolveDocument(PhotoAssetIdentity.MEDIA_DOCUMENTS_AUTHORITY, "image:$oversized")).startsWith("src:")
        // A user-prefixed authority is another profile's MediaStore, and a look-alike authority is
        // just another provider: neither is a local row, whatever `_id` it answers with.
        assertThat(resolve("10@media", "external", "images", "media", "7", rowId = "7")).startsWith("src:")
        assertThat(resolve("media.example", "external", "images", "media", "7", rowId = "7")).startsWith("src:")
        assertThat(resolve("alps.example", "pictures", "7", rowId = "x".repeat(100_000))).matches("src:[0-9a-f]{64}")
    }

    private fun resolve(authority: String, vararg segments: String, rowId: String? = null): String? =
        resolveWith(authority, segments.toList()) { rowId }

    private fun resolveWith(authority: String, segments: List<String>, rowId: () -> String?): String? =
        PhotoAssetIdentity.resolve(PickedImageLocation("content", authority, segments), currentUserId = 0, rowId)

    private fun resolveDocument(authority: String, documentId: String): String? = PhotoAssetIdentity.resolve(
        PickedImageLocation("content", authority, listOf("document", documentId), documentId),
        currentUserId = 0
    ) { error("Document providers are never queried for a row ID") }
}
