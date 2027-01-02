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
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDrivePhonesTest : RoomDriveDerivedFixture() {
    private val added = mutableSetOf<String>()

    /** The walks each deleted copy had. Any other one is unseen by every deletion. */
    private val deleted = mutableSetOf<String>()
    private val log = mutableListOf<String>()

    @Test
    fun noWalkIsLostAndPhonesWaitOnlyWhereTheyMust() = runTest {
        for (seed in 1..RUNS) {
            val phones = start()
            val random = Random(seed)
            repeat(STEPS) { act(random, phones, it) }
            val settled = (1..SETTLING).map { phones.map { phone -> phone.trySync() } }.last().all { it }
            val hikes = phones.map { it.read() }
            val game = "seed $seed: $log"
            for (walk in added - deleted) {
                assertWithMessage("$walk, $game").that(hikes.any { it.has(walk) }).isTrue()
            }
            if (settled) {
                assertWithMessage(game).that(hikes.toSet()).hasSize(1)
            } else if (remote().hike != null && phones.none { it.sentJoin() }) {
                assertWithMessage(game).that(hikes.mapNotNull { it?.customName }.toSet().size).isGreaterThan(1)
            }
        }
    }

    private suspend fun TestScope.start(): List<Phone> {
        files.records.clear()
        for (record in listOf(added, deleted, log)) record.clear()
        val (first, second) = pairedWithoutHeights()
        return listOf(first, second, phone().also { it.sync() })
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

    private fun ArchivedHike?.has(walk: String) = this?.walks.orEmpty().any { it.id == walk }

    private companion object {
        const val RUNS = 100
        const val STEPS = 20
        const val ACTIONS = 9
        const val SETTLING = 4
    }
}
