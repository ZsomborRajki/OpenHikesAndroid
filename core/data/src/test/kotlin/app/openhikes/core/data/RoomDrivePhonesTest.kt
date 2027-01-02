package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedHike
import com.google.common.truth.Truth.assertWithMessage
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Three phones rename, walk, open, delete, restore and sync one hike in any order, and some uploads
 * fail before or after Drive has them. Every walk has an ID of its own, which tells what was lost.
 * A phone may be left waiting over names that differ, a deletion its restore never saw, or a restore
 * after its deletion was sent joined with another phone's edit.
 *
 * In half the games the hiker also deletes the app's hidden data in Drive at any moment. Then a phone
 * may also be left waiting if Drive had not answered its restore, or the deletion before it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDrivePhonesTest : RoomDriveDerivedFixture() {
    private val added = mutableSetOf<String>()

    /** The walks each deleted copy had. Any other one is unseen by every deletion. */
    private val deleted = mutableSetOf<String>()
    private val log = mutableListOf<String>()

    @Test
    fun noWalkIsLostAndPhonesWaitOnlyWhereTheyMust() = play(wipes = false)

    @Test
    fun noWalkIsLostIfTheHiddenDataIsDeletedAtAnyMoment() = play(wipes = true)

    /** Whoever is first to sync after a wipe, the others follow. */
    @Test
    fun aDeletionOutlivesTheHiddenDataInAnyOrderOfSyncs() = runTest {
        for (seed in 1..RUNS) {
            val phones = start()
            val random = Random(seed)
            repeat(STEPS) {
                mayWipe(random)
                act(random, phones, it)
            }
            if (!settle(phones) || phones.first().read() == null) continue
            val agreed = phones.first().read()
            files.wipe()
            assertWithMessage("seed $seed: $log").that(settle(phones.shuffled(random))).isTrue()
            assertWithMessage("seed $seed: $log").that(phones.map { it.read() }.toSet()).containsExactly(agreed)

            val (deleter, other, last) = phones.shuffled(random)
            deleter.hikes.deleteHikeById("hill")
            deleter.sync()
            if (random.nextBoolean()) other.sync()
            files.wipe()
            val order = listOf(last) + listOf(deleter, other).shuffled(random)
            assertWithMessage("seed $seed: $log").that(settle(order)).isTrue()
            assertWithMessage("seed $seed: $log").that(phones.map { it.read() }.toSet()).containsExactly(null)
        }
    }

    private suspend fun settle(phones: List<Phone>) =
        (1..SETTLING).map { phones.map { phone -> phone.trySync() } }.last().all { it }

    private fun play(wipes: Boolean) = runTest {
        for (seed in 1..RUNS) {
            val phones = start()
            val random = Random(seed)
            repeat(STEPS) {
                if (wipes) mayWipe(random)
                act(random, phones, it)
            }
            val settled = settle(phones)
            val hikes = phones.map { it.read() }
            val game = "seed $seed: $log"
            for (walk in added - deleted) {
                assertWithMessage("$walk, $game").that(hikes.any { it.has(walk) }).isTrue()
            }
            if (settled) {
                assertWithMessage(game).that(hikes.toSet()).hasSize(1)
            } else if (phones.none { it.mayWait(wipes) } && remote().hike != null) {
                assertWithMessage(game).that(hikes.mapNotNull { it?.customName }.toSet().size).isGreaterThan(1)
            }
        }
    }

    private suspend fun TestScope.start(): List<Phone> {
        files.wipe()
        for (record in listOf(added, deleted, log)) record.clear()
        val (first, second) = pairedWithoutHeights()
        return listOf(first, second, phone().also { it.sync() })
    }

    private fun mayWipe(random: Random) {
        if (random.nextInt(STEPS) >= WIPES) return
        files.wipe()
        log += "wiped"
    }

    private suspend fun TestScope.act(random: Random, phones: List<Phone>, step: Int) {
        val index = random.nextInt(phones.size)
        val phone = phones[index]
        val hike = phone.read()
        when (random.nextInt(ACTIONS)) {
            0 -> if (hike != null) {
                phone.hikes.updateCustomName("hill", "Name $step")
                log += "$index renames"
            }
            1 -> if (hike != null) {
                phone.walks.insert(walk("walk-$step"))
                added += "walk-$step"
                log += "$index walks"
            }
            2 -> if (hike != null && random.nextBoolean()) {
                phone.hikes.deleteHikeById("hill")
                deleted += hike.walks.map { it.id }
                log += "$index deletes"
            }
            3 -> if (hike?.surfaceMetersByCategory?.isEmpty() == true) {
                phone.storeBreakdowns(step, this)
                log += "$index opens"
            }
            4 -> if (hike == null) {
                importBackup(phone, archive = flat)
                log += "$index restores"
            }
            else -> phone.syncOverABadConnection(random).also { log += "$index syncs: $it" }
        }
    }

    private suspend fun Phone.syncOverABadConnection(random: Random): String {
        val fail: suspend () -> Unit = { throw IOException("No connection") }
        val outcome = random.nextInt(4)
        if (outcome == 0) files.beforeCreate = fail
        if (outcome == 1) files.afterCreate = { fail() }
        val done = trySync()
        files.beforeCreate = {}
        files.afterCreate = {}
        return "$outcome $done"
    }

    private suspend fun Phone.trySync(): Boolean = try {
        sync()
        true
    } catch (_: IOException) {
        false
    }

    private suspend fun Phone.sentJoin(): Boolean {
        val receipt = db.portable.hikeRevisionDao().get("hill")?.appliedRevision.orEmpty()
        return '@' in receipt.substringAfter('~', "")
    }

    private suspend fun Phone.mayWait(wipes: Boolean) = sentJoin() || (wipes && unanswered())

    /** Before the wipe, Drive had not answered the restore, or the deletion that it undoes. */
    private suspend fun Phone.unanswered(): Boolean {
        val checkpoint = db.local.driveCheckpointDao().forAccount(files.account.id).singleOrNull()
        return read() != null && checkpoint?.fileId == ""
    }

    private fun ArchivedHike?.has(walk: String) = this?.walks.orEmpty().any { it.id == walk }

    private companion object {
        const val RUNS = 100
        const val STEPS = 20
        const val ACTIONS = 9
        const val WIPES = 2
        const val SETTLING = 4
    }
}
