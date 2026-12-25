package app.openhikes.core.common.archive

import app.openhikes.core.common.backup.LibraryArchiveCodec
import app.openhikes.core.common.backup.LibraryArchiveCompletion
import app.openhikes.core.common.backup.LibraryArchiveManifest
import app.openhikes.core.common.backup.LibraryArchiveReadResult
import app.openhikes.core.common.backup.LibraryArchiveReader
import app.openhikes.core.common.backup.StagedArchiveHike
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.photos.HikeArchiveContents
import app.openhikes.core.common.photos.HikeArchiveReader
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What both readers of somebody else's zip do with an entry that tries to leave the archive: the
 * library backup's and the shared hike's. [ArchivePathTest] covers the check itself.
 */
class ArchiveReadersStayInsideTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var parent: File
    private lateinit var staging: File
    private val evil = "evil".encodeToByteArray()

    @Before
    fun createStagingFolder() {
        parent = temporaryFolder.newFolder("parent")
        staging = File(parent, "staging").apply { mkdirs() }
    }

    @Test
    fun aSharedHikesPhotoLeavingTheArchiveIsNeitherKeptNorWritten() {
        listOf(
            "../Photos/evil.jpeg",
            "Hike/Photos/../../../Photos/evil.jpeg",
            "Hike/Photos/..",
            "/Photos/evil.jpeg",
            "\\Photos\\evil.jpeg",
            "..\\Photos\\evil.jpeg",
            "C:\\Photos\\evil.jpeg"
        ).forEach { name ->
            val contents = readHike(zipOf(GPX_ENTRY, name to evil))

            assertWithMessage(name).that(contents.photoFiles).isEmpty()
            assertNothingStaged(name)
        }
    }

    @Test
    fun aBackupsPhotoLeavingTheArchiveIsNeitherKeptNorWritten() {
        listOf(
            "../hikes/1/photos/evil.jpeg",
            "hikes/1/photos/../../../hikes/1/photos/evil.jpeg",
            "hikes/1/photos/..",
            "/hikes/1/photos/evil.jpeg",
            "\\hikes\\1\\photos\\evil.jpeg",
            "..\\hikes\\1\\photos\\evil.jpeg",
            "C:\\hikes\\1\\photos\\evil.jpeg"
        ).forEach { name ->
            assertWithMessage(name).that(readBackup(backupOf(name to evil))).isEmpty()
            assertNothingStaged(name)
        }
    }

    @Test
    fun aFolderWhoseNameOnlyBeginsLikeTheHikesIsNotTheHikes() {
        val contents = readHike(
            zipOf(GPX_ENTRY, "Hike-evil/Photos/1.jpeg" to evil, "Hike/Photos-evil/2.jpeg" to evil)
        )
        val hikes = readBackup(
            zipOf(
                "Backup/library.json" to manifest,
                "Backup-evil/hikes/1/photos/1.jpeg" to evil,
                "Backup/hikes-evil/1/photos/2.jpeg" to evil,
                "Backup/library-complete.json" to completion
            )
        )

        assertThat(contents.photoFiles).isEmpty()
        assertThat(contents.photoFileFor("../Hike-evil/Photos/1.jpeg")).isNull()
        assertThat(hikes).isEmpty()
    }

    @Test
    fun aLinkPointingOutOfTheArchiveIsStagedAsTheFewBytesItIs() {
        val outside = File(parent, "outside.txt").apply { writeText("the hiker's own") }
        val target = "../outside.txt".encodeToByteArray()

        val photo = readHike(asSymbolicLink(zipOf(GPX_ENTRY, "Hike/Photos/1.jpeg" to target), "Hike/Photos/1.jpeg"))
            .photoFiles.getValue("Photos/1.jpeg")
        val backupPhoto = readBackup(
            asSymbolicLink(backupOf("hikes/1/photos/1.jpeg" to target), "hikes/1/photos/1.jpeg")
        ).single().photoFiles.getValue("photos/1.jpeg")

        listOf(photo, backupPhoto).forEach { staged ->
            assertThat(Files.isSymbolicLink(staged.toPath())).isFalse()
            assertThat(staged.parentFile).isEqualTo(staging)
            assertThat(staged.readBytes()).isEqualTo(target)
        }
        assertThat(outside.readText()).isEqualTo("the hiker's own")
    }

    @Test
    fun aNameLongerThanAFilesMayBeIsStagedUnderAShortOne() {
        val name = "a".repeat(LONG_NAME_LENGTH) + ".jpeg"

        val photo = readHike(zipOf(GPX_ENTRY, "Hike/Photos/$name" to evil)).photoFiles.getValue("Photos/$name")
        val backupPhoto = readBackup(backupOf("hikes/1/photos/$name" to evil)).single().photoFiles
            .getValue("photos/$name")

        assertThat(photo).isEqualTo(File(staging, "photo-0"))
        assertThat(backupPhoto).isEqualTo(File(staging, "photo-1"))
    }

    private fun assertNothingStaged(name: String) {
        assertWithMessage(name).that(staging.list()).isEmpty()
        assertWithMessage(name).that(parent.list()).asList().containsExactly("staging")
    }

    private fun readHike(zip: ByteArray): HikeArchiveContents {
        val result = HikeArchiveReader.read(ByteArrayInputStream(zip), staging)
        assertThat(result).isInstanceOf(GpxParseResult.Success::class.java)
        return (result as GpxParseResult.Success).value
    }

    private fun readBackup(zip: ByteArray): List<StagedArchiveHike> {
        val result = LibraryArchiveReader.read(ByteArrayInputStream(zip), staging)
        assertThat(result).isInstanceOf(LibraryArchiveReadResult.Staged::class.java)
        return (result as LibraryArchiveReadResult.Staged).hikes
    }

    private fun backupOf(entry: Pair<String, ByteArray>): ByteArray =
        zipOf("library.json" to manifest, entry, "library-complete.json" to completion)

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /**
     * [zip] with its entry [name] marked as a symbolic link the way `zip --symlinks` marks one: made
     * on Unix, with a link's file mode, its contents being where it points. `ZipOutputStream` cannot
     * write that itself.
     */
    private fun asSymbolicLink(zip: ByteArray, name: String): ByteArray {
        val bytes = ByteBuffer.wrap(zip.copyOf()).order(ByteOrder.LITTLE_ENDIAN)
        val at = (0..zip.size - CENTRAL_HEADER_BYTES).first { start ->
            bytes.getInt(start) == CENTRAL_HEADER_SIGNATURE &&
                String(zip, start + CENTRAL_HEADER_BYTES, bytes.getShort(start + NAME_LENGTH_OFFSET).toInt()) == name
        }
        bytes.put(at + MADE_ON_OFFSET, MADE_ON_UNIX)
        bytes.putInt(at + ATTRIBUTES_OFFSET, SYMBOLIC_LINK_MODE shl Short.SIZE_BITS)
        return bytes.array()
    }

    private companion object {
        val GPX_ENTRY = "Hike/Hike.gpx" to "<gpx/>".encodeToByteArray()
        val manifest = LibraryArchiveCodec.encodeManifest(
            LibraryArchiveManifest(createdAtEpochMillis = 1_780_000_000_000L, hikeCount = 0)
        )
        val completion = LibraryArchiveCodec.encodeCompletion(LibraryArchiveCompletion(0, 0))

        /** Far past the 255 bytes a file's name may have. */
        const val LONG_NAME_LENGTH = 5_000

        const val CENTRAL_HEADER_SIGNATURE = 0x02014B50
        const val CENTRAL_HEADER_BYTES = 46
        const val MADE_ON_OFFSET = 5
        const val NAME_LENGTH_OFFSET = 28
        const val ATTRIBUTES_OFFSET = 38
        const val MADE_ON_UNIX: Byte = 3

        /** `S_IFLNK` with every permission, as Unix writes a link's mode: octal 120777. */
        const val SYMBOLIC_LINK_MODE = 0xA1FF
    }
}
