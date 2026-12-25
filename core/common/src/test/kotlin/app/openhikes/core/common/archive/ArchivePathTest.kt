package app.openhikes.core.common.archive

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class ArchivePathTest {
    @Test
    fun aPathInsideTheArchiveComesBackAsItsCleanSegments() {
        val paths = mapOf(
            "photos/1.jpeg" to "photos/1.jpeg",
            "photos/./1.jpeg" to "photos/1.jpeg",
            "./photos//1.jpeg" to "photos/1.jpeg",
            " photos/1.jpeg " to "photos/1.jpeg",
            "photos\\1.jpeg" to "photos/1.jpeg",
            "photos/" to "photos",
            // Dots that are part of a name are no step up.
            "photos/..1.jpeg" to "photos/..1.jpeg",
            "photos/1..jpeg" to "photos/1..jpeg",
            "photos/.../1.jpeg" to "photos/.../1.jpeg"
        )

        paths.forEach { (path, inside) ->
            assertWithMessage(path).that(ArchivePath.insideOrNull(path)).isEqualTo(inside)
        }
    }

    @Test
    fun aStepUpAnywhereInThePathIsRefused() {
        listOf(
            "..",
            "../1.jpeg",
            "photos/../1.jpeg",
            "photos/../../1.jpeg",
            "photos/..",
            "photos/../",
            "./../1.jpeg",
            " ../1.jpeg",
            "..\\1.jpeg",
            "photos\\..\\1.jpeg",
            "photos\\..",
            "photos/..\\1.jpeg"
        ).forEach { path -> assertWithMessage(path).that(ArchivePath.insideOrNull(path)).isNull() }
    }

    @Test
    fun anAbsolutePathIsRefused() {
        listOf(
            "/photos/1.jpeg",
            "//host/photos/1.jpeg",
            " /photos/1.jpeg",
            "\\photos\\1.jpeg",
            "\\\\host\\photos\\1.jpeg",
            "C:\\photos\\1.jpeg",
            "C:/photos/1.jpeg",
            "c:1.jpeg"
        ).forEach { path -> assertWithMessage(path).that(ArchivePath.insideOrNull(path)).isNull() }
    }

    @Test
    fun aUriIsRefused() {
        listOf("file:///etc/passwd", "file:photos/1.jpeg", "https://example.com/1.jpeg", "content://photos/1")
            .forEach { path ->
                assertWithMessage(path).that(ArchivePath.insideOrNull(path)).isNull()
                assertWithMessage(path).that(ArchivePath.isUri(path)).isTrue()
            }
        listOf("photos/1.jpeg", "photos/12:30.jpeg", "12:30.jpeg", "", "://photos").forEach { path ->
            assertWithMessage(path).that(ArchivePath.isUri(path)).isFalse()
        }
    }

    @Test
    fun aPathThatNamesNothingIsRefused() {
        listOf("", " ", ".", "./", "./.", "/", "\\", "//").forEach { path ->
            assertWithMessage("\"$path\"").that(ArchivePath.insideOrNull(path)).isNull()
        }
    }

    @Test
    fun aNameThatIsAStepUpOnlyOnceDecodedStaysThatName() {
        // Nothing decodes or normalizes a path, here or afterwards, so these lead nowhere.
        listOf(
            "%2e%2e/1.jpeg",
            "photos/%2E%2E%2F1.jpeg",
            "photos/%252e%252e/1.jpeg",
            "\uFF0E\uFF0E/1.jpeg",
            "photos/\u2024\u2024/1.jpeg",
            "photos/\u2025/1.jpeg",
            "..\u2215..\u22151.jpeg"
        ).forEach { path -> assertWithMessage(path).that(ArchivePath.insideOrNull(path)).isEqualTo(path) }
    }

    @Test
    fun aFolderWhoseNameOnlyBeginsLikeAnotherStaysItsOwn() {
        assertThat(ArchivePath.insideOrNull("photos-evil/1.jpeg")).isEqualTo("photos-evil/1.jpeg")
        assertThat(ArchivePath.insideOrNull("photos/../photos-evil/1.jpeg")).isNull()
    }

    @Test
    fun aVeryLongPathIsKeptWholeAndStillChecked() {
        val name = "a".repeat(LONG_NAME_LENGTH)
        val deep = List(LONG_NAME_LENGTH) { "a" }.joinToString("/")

        assertThat(ArchivePath.insideOrNull("photos/$name")).isEqualTo("photos/$name")
        assertThat(ArchivePath.insideOrNull("photos/$name/../..")).isNull()
        assertThat(ArchivePath.insideOrNull(deep)).isEqualTo(deep)
        assertThat(ArchivePath.insideOrNull("$deep/..")).isNull()
    }

    @Test
    fun anEntryToPassOverHasNoPlace() {
        listOf(
            "__MACOSX/photos/._1.jpeg",
            "__MACOSX/photos/1.jpeg",
            "./__MACOSX/1.jpeg",
            ".DS_Store",
            "photos/.hidden.jpeg",
            "photos\\.hidden.jpeg",
            "../photos/1.jpeg",
            "/photos/1.jpeg",
            ""
        ).forEach { name -> assertWithMessage(name).that(ArchivePath.ofEntryOrNull(name)).isNull() }
    }

    @Test
    fun anEntryThatOnlyLooksLikeOneToPassOverIsKept() {
        listOf("photos/1.jpeg", "photos/__MACOSX/1.jpeg", "__MACOSX-evil/1.jpeg", ".hidden/1.jpeg").forEach { name ->
            assertWithMessage(name).that(ArchivePath.ofEntryOrNull(name)).isEqualTo(name)
        }
    }

    private companion object {
        const val LONG_NAME_LENGTH = 5_000
    }
}
