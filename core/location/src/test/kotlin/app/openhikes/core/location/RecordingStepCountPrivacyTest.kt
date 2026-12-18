package app.openhikes.core.location

import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.location.StepEvidenceRecording.Companion.LONG_EAST_MID
import app.openhikes.core.location.StepEvidenceRecording.Companion.assertDrewTheLongEastBranch
import app.openhikes.core.model.RecordingPoint
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Step counts help draw a route and are never kept: a recording that used them to settle a fork
 * writes none of them to its crash-safe journal, and its saved hike and GPX export carry none.
 * The counts here start from a value no coordinate or time in the recording shares, so any of
 * them written in any form (text, or a 4- or 8-byte integer or double either way round) shows.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingStepCountPrivacyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun theJournalHoldsTheSamePointsWithStepsAsWithoutAndNoCount() = runTest {
        val withSteps = record(counting = true)
        val withoutSteps = record(counting = false)
        try {
            assertThat(withSteps.emittedCounts).isNotEmpty()
            assertThat(withSteps.journalPoints()).isEqualTo(withoutSteps.journalPoints())
            assertNoCountIn(withSteps.journalDirectory, withSteps.emittedCounts)
        } finally {
            withSteps.close()
            withoutSteps.close()
        }
    }

    @Test
    fun theSavedHikeAndItsGpxCarryNoCount() = runTest {
        val recording = record(counting = true)
        try {
            val hike = recording.controller.stop(customName = null, offeredTitle = null).getOrThrow()
            assertDrewTheLongEastBranch(recording.hikeRepository.lastFinalizedPrepared!!)

            val gpx = GpxExporter.exportXml(hike)
            for (count in recording.emittedCounts) {
                assertWithMessage("count $count").that(gpx).doesNotContain(count.toString())
            }
            assertThat(gpx.lowercase()).doesNotContain("step")
            assertThat(hike.toString()).doesNotContain(recording.emittedCounts.first().toString())
        } finally {
            recording.close()
        }
    }

    /** The long fork, its east branch walked and counted when [counting], still recording. */
    private suspend fun TestScope.record(counting: Boolean): StepEvidenceRecording {
        val recording = StepEvidenceRecording(this, tempFolder.newFolder(), eastMid = LONG_EAST_MID)
        recording.steps = CANARY_START
        recording.sensor.isAvailable = counting
        recording.walkApproach()
        recording.crossTheLongFork()
        recording.journal.flush()
        return recording
    }

    private suspend fun StepEvidenceRecording.journalPoints(): List<RecordingPoint> = journal.loadSession()!!.points

    private fun assertNoCountIn(directory: File, counts: List<Long>) {
        val files = directory.walkTopDown().filter { it.isFile }.toList()
        assertThat(files).isNotEmpty()
        for (file in files) {
            val bytes = file.readBytes()
            for (count in counts) {
                for (encoding in encodings(count)) {
                    assertWithMessage("${file.name} holds count $count").that(bytes.indexOf(encoding)).isEqualTo(-1)
                }
            }
        }
    }

    private fun encodings(count: Long): List<ByteArray> = buildList {
        add(count.toString().toByteArray())
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            add(ByteBuffer.allocate(Long.SIZE_BYTES).order(order).putLong(count).array())
            add(ByteBuffer.allocate(Int.SIZE_BYTES).order(order).putInt(count.toInt()).array())
            add(ByteBuffer.allocate(Long.SIZE_BYTES).order(order).putDouble(count.toDouble()).array())
            add(ByteBuffer.allocate(Int.SIZE_BYTES).order(order).putFloat(count.toFloat()).array())
        }
    }

    private fun ByteArray.indexOf(needle: ByteArray): Int =
        (0..size - needle.size).firstOrNull { start -> needle.indices.all { this[start + it] == needle[it] } } ?: -1

    private companion object {
        /** A count no coordinate, time, or accuracy in these recordings shares a digit run with. */
        const val CANARY_START = 86_420_000L
    }
}
