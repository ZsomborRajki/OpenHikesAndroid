package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.sync.DriveVersion
import app.openhikes.core.common.sync.HikePart
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeTrailBreakdowns
import app.openhikes.core.model.RouteHeightSamples
import app.openhikes.core.model.TrailBreakdown
import app.openhikes.core.model.TrailDifficulty
import app.openhikes.core.model.TrailSurface
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Opening a hike stores surfaces, difficulty and heights, which is never an edit by the hiker. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveDerivedValuesTest : RoomDriveFixture() {
    private val flat = trail.copy(route = trail.route.map { it.copy(elevationMeters = null) })
    private val trimmed = flat.copy(distanceMeters = 200.0, route = flat.route.take(2), originalRoute = flat.route)

    @Test
    fun aTrimSurvivesBreakdownsStoredOnAnotherPhone() = runTest { keepsTheTrim { storeBreakdowns(it, this@runTest) } }

    @Test
    fun aTrimSurvivesHeightsFilledOnAnotherPhone() = runTest { keepsTheTrim { fillHeights(it, this@runTest) } }

    private suspend fun TestScope.keepsTheTrim(derive: suspend Phone.(Int) -> Unit) {
        for (seed in 1..VALUES) {
            for (editorFirst in listOf(true, false)) {
                files.records.clear()
                val (editor, viewer) = pairedWithoutHeights()
                viewer.derive(seed)
                editor.trim()
                val edited = checkNotNull(editor.read())
                val order = if (editorFirst) listOf(editor, viewer) else listOf(viewer, editor)
                repeat(2) { for (phone in order) phone.sync() }
                assertThat(editor.read()).isEqualTo(edited)
                assertThat(viewer.read()).isEqualTo(edited)
                assertThat(remote().hike).isEqualTo(edited)
            }
        }
    }

    @Test
    fun aTrimOnThePhoneThatStoredTheValuesReachesTheOther() = runTest {
        for (seed in 1..VALUES) {
            files.records.clear()
            val (editor, viewer) = pairedWithoutHeights()
            editor.storeBreakdowns(seed, this)
            editor.trim()
            viewer.fillHeights(seed, this)
            viewer.sync()
            editor.sync()
            viewer.sync()
            assertThat(viewer.read()?.route).isEqualTo(trimmed.route)
            assertThat(viewer.read()).isEqualTo(editor.read())
        }
    }

    @Test
    fun phonesThatOnlyStoredDifferentValuesSettleOnOneFile() = runTest {
        for (seed in 1..VALUES) {
            files.records.clear()
            val (first, second) = pairedWithoutHeights()
            first.storeBreakdowns(seed, this)
            if (seed % 2 == 0) second.storeBreakdowns(seed + 1, this) else second.fillHeights(seed, this)
            val stored = listOf(first.read(), second.read())
            repeat(2) {
                first.sync()
                second.sync()
            }
            assertThat(files.records).hasSize(1)
            assertThat(first.read()).isIn(stored)
            assertThat(second.read()).isEqualTo(first.read())
            val uploads = files.uploads
            first.sync()
            second.sync()
            assertThat(files.uploads).isEqualTo(uploads)
        }
    }

    @Test
    fun aTrimSurvivesValuesARenameAndAThirdPhoneInAnyOrderOfSyncs() = runTest {
        for ((seed, turns) in listOf("ABC", "ACB", "BAC", "BCA", "CAB", "CBA").withIndex()) {
            files.records.clear()
            val (editor, viewer) = pairedWithoutHeights()
            val other = phone().also { it.sync() }
            val phones = mapOf('A' to editor, 'B' to viewer, 'C' to other)
            // The heights and the breakdowns can be ready at different times, with a sync between.
            viewer.fillHeights(seed + 1, this)
            if (seed % 2 == 0) viewer.sync()
            viewer.storeBreakdowns(seed + 1, this)
            editor.trim()
            other.storeBreakdowns(seed + 9, this)
            viewer.hikes.updateCustomName("hill", "Ridge")
            repeat(2) { for (turn in turns) phones.getValue(turn).sync() }
            for (phone in phones.values) {
                assertThat(phone.read()).isEqualTo(trimmed.copy(customName = "Ridge", rawRoutePointCount = 0))
            }
            assertThat(files.records).hasSize(1)
        }
    }

    @Test
    fun anUploadOfDerivedValuesWithoutAReplyIsRepeatedAndStillLosesToATrim() = runTest {
        for (seed in 1..VALUES) {
            files.records.clear()
            val (editor, viewer) = pairedWithoutHeights()
            viewer.storeBreakdowns(seed, this)
            val landed = seed % 2 == 0
            if (landed) {
                files.afterCreate = { throw IOException("No reply") }
            } else {
                files.beforeCreate = { throw IOException("Offline") }
            }
            viewer.expectRetry()
            files.beforeCreate = {}
            files.afterCreate = {}
            val editorFirst = seed % 4 < 2
            // Without its checkpoint, a phone needs the file it last agreed on to repeat an upload.
            if (landed || !editorFirst) viewer.loseCheckpoints()
            viewer.hikes.updateCustomName("hill", "Ridge")
            editor.trim()
            val order = if (editorFirst) listOf(editor, viewer) else listOf(viewer, editor)
            repeat(2) { for (phone in order) phone.sync() }
            assertThat(viewer.read()).isEqualTo(trimmed.copy(customName = "Ridge", rawRoutePointCount = 0))
            assertThat(editor.read()).isEqualTo(viewer.read())
        }
    }

    @Test
    fun anUploadAnOlderBuildAttemptedWithDerivedValuesIsRepeatedExactly() = runTest {
        for (renameLater in listOf(false, true)) {
            files.records.clear()
            val (first, second) = pairedWithoutHeights()
            first.storeBreakdowns(seed = 4, scope = this)
            files.beforeCreate = { throw IOException("Offline") }
            first.expectRetry()
            files.beforeCreate = {}
            val attempt = first.asSentByAnOlderBuild()
            first.loseCheckpoints()
            if (renameLater) first.hikes.updateCustomName("hill", "Morning")
            first.sync()
            if (!renameLater) assertThat(remote().version).isEqualTo(attempt)
            assertThat(remote().version.parts[HikePart.TRAIL]).isEqualTo(attempt.parts[HikePart.TRAIL])
            second.sync()
            assertThat(second.read()).isEqualTo(first.read())
        }
    }

    /** Older builds gave derived values the order of an edit, in the receipt too. */
    private suspend fun Phone.asSentByAnOlderBuild(): DriveVersion {
        val sent = DriveVersion.decode(db.local.driveCheckpointDao().forAccount(files.account.id).single().versionJson)
        val stamp = sent.parts.getValue(HikePart.TRAIL).copy(order = sent.clock.values.sum())
        val older = sent.copy(parts = sent.parts + (HikePart.TRAIL to stamp))
        val revisions = db.portable.hikeRevisionDao()
        val receipt = checkNotNull(revisions.get("hill")?.appliedRevision)
        assertThat(receipt).contains(sent.fingerprint())
        revisions.rememberSync("hill", receipt.replace(sent.fingerprint(), older.fingerprint()))
        return older
    }

    private suspend fun TestScope.pairedWithoutHeights(): Pair<Phone, Phone> {
        val first = phone()
        val second = phone()
        first.seed(flat)
        first.sync()
        second.sync()
        return first to second
    }

    private suspend fun Phone.trim(to: ArchivedHike = trimmed) {
        val rows = to.toRestoredRows(emptyMap())
        check(hikes.updateExistingHikeWithRoute(rows.hike, rows.routeChunks))
        hikes.replaceOriginalRouteChunks("hill", rows.originalRouteChunks)
    }

    private fun Phone.repository(scope: TestScope) = createTestLibrary(
        db.portable,
        db.local,
        TestClock(),
        StandardTestDispatcher(scope.testScheduler),
        routeCommits
    )

    private suspend fun Phone.storeBreakdowns(seed: Int, scope: TestScope) {
        val route = checkNotNull(read()).route.map { it.toRouteCoordinate() }
        val breakdowns = HikeTrailBreakdowns(
            surface = TrailBreakdown.fromMeters(mapOf(TrailSurface.UNMAPPED to 100.0 + seed)),
            difficulty = TrailBreakdown.fromMeters(mapOf(TrailDifficulty.UNMAPPED to 100.0 + seed))
        )
        val revision = TrailWalkRecord.routeRevision(route)
        assertThat(repository(scope).saveTrailBreakdowns(HikeId("hill"), revision, breakdowns).getOrThrow()).isTrue()
    }

    private suspend fun Phone.fillHeights(seed: Int, scope: TestScope) {
        val route = checkNotNull(read()).route.map { it.toRouteCoordinate() }
        val samples = RouteHeightSamples(
            routePointCount = route.size,
            indexes = route.indices.toList(),
            coordinates = route,
            heights = route.indices.map { 50.0 * seed + it },
            routeRevision = TrailWalkRecord.routeRevision(route)
        )
        assertThat(repository(scope).fillHikeElevation(HikeId("hill"), samples).getOrThrow()).isTrue()
    }

    private companion object {
        // Enough values that a tie broken by digest could not keep the trim every time.
        const val VALUES = 12
    }
}
