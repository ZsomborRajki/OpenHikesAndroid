package app.openhikes.core.network

import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import java.time.Duration
import org.junit.After
import org.junit.Before
import org.junit.Test

class CacheDirectoryTest {
    private lateinit var tempDir: File
    private val clock = TestClock(1_780_000_000_000L)

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("cache-directory-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun temporaryFilesLeftOverMoreThanAnHourAgoAreRemovedWhenTheDirectoryIsFirstOpened() {
        keptFile("a")
        // One a killed process left this build's way, and one in the fixed name earlier builds used.
        temporaryFile("a.ohtc.3f2c7f5e-9a51-4c3e-8d1b-6f0e2a9b7c41.tmp", ageMillis = OVER_AN_HOUR)
        temporaryFile("b.ohtc.tmp", ageMillis = OVER_AN_HOUR)

        CacheDirectory(tempDir, EXTENSION, clock).open()

        assertThat(names()).containsExactly("a.ohtc")
    }

    @Test
    fun aLeftoverIsRemovedWhenTheDirectoryIsTrimmed() {
        val directory = CacheDirectory(tempDir, EXTENSION, clock)
        directory.open()
        val leftover = temporaryFile("a.ohtc.5d9e1c2b-7f3a-4b8e-9c0d-1e2f3a4b5c6d.tmp", ageMillis = OVER_AN_HOUR)
        directory.open()
        // Opened once already, the directory is swept again only when it is trimmed.
        assertThat(leftover.exists()).isTrue()

        directory.write("b", byteArrayOf(2))
        directory.trim(maxFiles = 10)

        assertThat(names()).containsExactly("b.ohtc")
    }

    @Test
    fun aTrimWithAnAgeLimitRemovesWhatIsOlderAndLeavesTheRest() {
        val directory = CacheDirectory(tempDir, EXTENSION, clock)
        directory.write("old", byteArrayOf(1))
        clock.advanceBy(Duration.ofMillis(1))
        directory.write("young", byteArrayOf(2))
        clock.advanceBy(Duration.ofMillis(OVER_AN_HOUR - 1))

        directory.trim(maxFiles = 10, maxAgeMillis = OVER_AN_HOUR - 1)

        assertThat(names()).containsExactly("young.ohtc")
    }

    @Test
    fun aTemporaryFileNoOlderThanAnHourIsLeftForTheWriteThatMayStillOwnIt() {
        val young = temporaryFile(
            "a.ohtc.0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d.tmp",
            ageMillis = CacheDirectory.LEFTOVER_AFTER_MILLIS
        )
        val directory = CacheDirectory(tempDir, EXTENSION, clock)

        directory.open()
        assertThat(young.exists()).isTrue()

        clock.advanceBy(Duration.ofMillis(1))
        directory.trim(maxFiles = 10)
        assertThat(young.exists()).isFalse()
    }

    @Test
    fun aTemporaryFileAWriteUnderWayOwnsSurvivesAnOpenAndATrimByAnotherInstanceOverTheDirectory() {
        val other = CacheDirectory(tempDir, EXTENSION, clock)
        var ownTemporary: File? = null
        var survivedTheOtherInstance = false
        val writer = CacheDirectory(
            tempDir,
            EXTENSION,
            clock,
            beforeMoveIntoPlace = { temporary ->
                ownTemporary = temporary
                // Another cache over the same directory is opened, writes, and trims while this
                // write waits to rename its temporary file.
                other.open()
                other.write("b", byteArrayOf(2))
                other.trim(maxFiles = 10)
                survivedTheOtherInstance = temporary.exists()
            }
        )

        assertThat(writer.write("a", byteArrayOf(1))).isTrue()

        assertThat(survivedTheOtherInstance).isTrue()
        assertThat(ownTemporary?.exists()).isFalse()
        assertThat(writer.file("a").readBytes()).isEqualTo(byteArrayOf(1))
        assertThat(names()).containsExactly("a.ohtc", "b.ohtc")
    }

    @Test
    fun theLastOfTwoOverlappingWritersOfOneFileIsKeptWholeThroughTemporaryFilesOfTheirOwn() {
        val temporaries = mutableListOf<File>()
        // A second writer of the same file: a fetch under another archive name, or another cache
        // over the same directory.
        val second = CacheDirectory(tempDir, EXTENSION, clock, beforeMoveIntoPlace = { temporaries += it })
        val first = CacheDirectory(
            tempDir,
            EXTENSION,
            clock,
            beforeMoveIntoPlace = { temporary ->
                temporaries += temporary
                // The second writer writes and renames while the first's file is still in its
                // temporary file.
                second.write("a", "second".encodeToByteArray())
            }
        )

        first.write("a", "first".encodeToByteArray())

        assertThat(temporaries).hasSize(2)
        assertThat(temporaries[0]).isNotEqualTo(temporaries[1])
        // The first writer renamed last, so its whole file is the one kept.
        assertThat(first.file("a").readText()).isEqualTo("first")
        assertThat(names()).containsExactly("a.ohtc")
    }

    @Test
    fun trimLetsTheFilesWrittenLongestAgoGoFirstPastTheFileOrByteLimit() {
        val directory = CacheDirectory(tempDir, EXTENSION, clock)
        for (name in listOf("a", "b", "c", "d")) {
            directory.write(name, ByteArray(10))
            clock.advanceBy(Duration.ofSeconds(1))
        }
        assertThat(directory.file("d").lastModified()).isEqualTo(clock.nowEpochMillis() - 1_000L)

        directory.trim(maxFiles = 3)
        assertThat(names()).containsExactly("b.ohtc", "c.ohtc", "d.ohtc")

        directory.trim(maxFiles = 3, maxBytes = 20)
        assertThat(names()).containsExactly("c.ohtc", "d.ohtc")
    }

    @Test
    fun aTrimThatFindsFilesItListedAlreadyRemovedByAnOverlappingTrimStillKeepsTheFileLimit() {
        val names = keptFilesWrittenInTurn(count = 10, size = 1)
        val rival = CacheDirectory(tempDir, EXTENSION, clock)
        var rivalTrimmed = false
        val disk = CountingCacheDisk(
            beforeRemove = {
                // Another trim over the same directory runs between this trim's listing and its
                // first removal, and removes the same two oldest files first.
                if (!rivalTrimmed) {
                    rivalTrimmed = true
                    rival.trim(maxFiles = 8)
                }
            }
        )

        CacheDirectory(tempDir, EXTENSION, clock, disk = disk).trim(maxFiles = 8)

        assertThat(rivalTrimmed).isTrue()
        assertThat(names()).containsExactlyElementsIn(names.drop(2))
    }

    @Test
    fun aTrimThatFindsFilesItListedAlreadyRemovedByAnOverlappingTrimStillKeepsTheByteLimit() {
        val names = keptFilesWrittenInTurn(count = 10, size = 10)
        val rival = CacheDirectory(tempDir, EXTENSION, clock)
        var rivalTrimmed = false
        val disk = CountingCacheDisk(
            beforeRemove = {
                if (!rivalTrimmed) {
                    rivalTrimmed = true
                    rival.trim(maxFiles = 600, maxBytes = 80)
                }
            }
        )

        CacheDirectory(tempDir, EXTENSION, clock, disk = disk).trim(maxFiles = 600, maxBytes = 80)

        assertThat(rivalTrimmed).isTrue()
        assertThat(names()).containsExactlyElementsIn(names.drop(2))
    }

    @Test
    fun filesWrittenAtTheSameTimeGoInTheOrderOfTheirNamesSoOverlappingTrimsPickTheSameOnes() {
        for (name in listOf("d", "b", "a", "c")) keptFile(name)

        CacheDirectory(tempDir, EXTENSION, clock).trim(maxFiles = 2)

        assertThat(names()).containsExactly("c.ohtc", "d.ohtc")
    }

    @Test
    fun aTrimOverAFullDirectoryListsItOnceAndLooksAtEachFileOnce() {
        val names = keptFilesWrittenInTurn(count = 512 + 35, size = 1)
        val disk = CountingCacheDisk()

        CacheDirectory(tempDir, EXTENSION, clock, disk = disk).trim(maxFiles = 512)

        assertThat(disk.listings).isEqualTo(1)
        assertThat(disk.looks).isEqualTo(512 + 35)
        assertThat(names()).containsExactlyElementsIn(names.drop(35))
    }

    @Test
    fun withNoByteLimitATrimUnderTheFileLimitLooksAtNoFileButATemporaryOne() {
        keptFilesWrittenInTurn(count = 100, size = 1)
        temporaryFile("a.ohtc.6b1d3c2a-8e4f-4a5b-9c6d-7e8f9a0b1c2d.tmp", ageMillis = OVER_AN_HOUR)
        val disk = CountingCacheDisk()
        val directory = CacheDirectory(tempDir, EXTENSION, clock, disk = disk)

        directory.trim(maxFiles = 512)
        assertThat(disk.listings).isEqualTo(1)
        assertThat(disk.looks).isEqualTo(1)
        assertThat(names()).hasSize(100)

        // A byte limit needs every file's size: still one look each.
        directory.trim(maxFiles = 512, maxBytes = Long.MAX_VALUE - 1)
        assertThat(disk.listings).isEqualTo(2)
        assertThat(disk.looks).isEqualTo(1 + 100)
    }

    private fun keptFile(name: String): File = File(tempDir, "$name$EXTENSION").apply {
        writeBytes(byteArrayOf(1))
        setLastModified(clock.nowEpochMillis())
    }

    /** [count] files of [size] bytes, each written a second after the one before; their names, oldest first. */
    private fun keptFilesWrittenInTurn(count: Int, size: Int): List<String> = (0 until count).map { index ->
        val name = "f${index.toString().padStart(4, '0')}$EXTENSION"
        File(tempDir, name).apply {
            writeBytes(ByteArray(size))
            setLastModified(clock.nowEpochMillis())
        }
        clock.advanceBy(Duration.ofSeconds(1))
        name
    }

    private fun temporaryFile(name: String, ageMillis: Long): File = File(tempDir, name).apply {
        writeBytes(byteArrayOf(1))
        setLastModified(clock.nowEpochMillis() - ageMillis)
    }

    private fun names(): List<String> = tempDir.list().orEmpty().toList()

    private companion object {
        const val EXTENSION = ".ohtc"
        const val OVER_AN_HOUR = CacheDirectory.LEFTOVER_AFTER_MILLIS + 1L
    }
}
