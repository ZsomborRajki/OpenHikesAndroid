package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertWithMessage
import kotlin.random.Random
import org.junit.Test

/**
 * Three phones cut, measure, fill, rename, delete and sync one hike in any order, also while
 * another phone is between its listing and its upload. Each cut is a new length, so the length a
 * hike ends with names the edit that won.
 */
class DriveHikePhonesTest {
    private val codec = DriveHikeCodec(EnglishHikeTitleWords)
    private val trail = ArchivedHike(
        "route",
        "Lake path",
        distanceMeters = 1_000.0,
        dateEpochMillis = 12L,
        route = List(3) { ArchivedRoutePoint(43.0 + it, 17.0) },
        rawRoutePointCount = 0
    )
    private val files = mutableListOf<DriveHike>()

    /** For every cut, the cuts its phone had seen when it was made. */
    private val cuts = mutableMapOf<Double, Set<String>>()

    /** Every cut, every name and the hike itself. Heights and breakdowns are no edits. */
    private val edits = mutableSetOf<String>()

    /** The edits the phone that deleted the hike had seen, for every deletion. */
    private val deletions = mutableListOf<Set<String>>()

    /** The edits each published version had seen, by its fingerprint. */
    private val known = mutableMapOf<String, Set<String>>()

    @Test
    fun noOrderOfSyncsLosesACutToDerivedValues() {
        for (seed in 1..RUNS) {
            val phones = play(Random(seed), olderBuilds = emptySet())
            val length = checkNotNull(phones.first().hike).distanceMeters
            assertWithMessage("seed $seed kept $length of $cuts")
                .that(cuts.values.none { length.toString() in it }).isTrue()
        }
    }

    @Test
    fun aPhoneOnAnOlderBuildStillSettlesWithTheOthers() {
        for (seed in 1..RUNS) play(Random(seed), olderBuilds = setOf(seed % PHONES))
    }

    @Test
    fun aDeletedHikeComesBackOnlyForAnEditNoDeletionSaw() {
        var deleted = 0
        var kept = 0
        for (seed in 1..RUNS * 4) {
            val phones = play(Random(seed), olderBuilds = emptySet(), deleting = true)
            val unseen = unseenEdits()
            assertWithMessage("seed $seed, unseen $unseen").that(phones.first().hike != null)
                .isEqualTo(unseen.isNotEmpty())
            if (deletions.isNotEmpty() && unseen.isEmpty()) deleted++
            if (deletions.isNotEmpty() && unseen.isNotEmpty()) kept++
        }
        // Both outcomes have to be common for the check above to mean anything.
        assertWithMessage("deleted").that(deleted).isGreaterThan(RUNS / 2)
        assertWithMessage("kept").that(kept).isGreaterThan(RUNS / 2)
    }

    @Test
    fun noDeletionLosesAnUnseenEditWithOlderBuildsAmongThePhones() {
        for (seed in 1..RUNS * 4) {
            val older = if (seed % 2 == 0) setOf(seed % PHONES) else setOf(seed % PHONES, (seed + 1) % PHONES)
            val phones = play(Random(seed), older, deleting = true)
            val unseen = unseenEdits()
            if (unseen.isNotEmpty()) {
                assertWithMessage("seed $seed lost $unseen").that(phones.first().hike).isNotNull()
            }
        }
    }

    private fun unseenEdits() = edits.filter { edit -> deletions.none { edit in it } }

    private fun play(random: Random, olderBuilds: Set<Int>, deleting: Boolean = false): List<Phone> {
        files.clear()
        cuts.clear()
        edits.clear()
        deletions.clear()
        val first = DriveHike.changed(trail.id, trail, null, "phone-0")
        files += first
        known.clear()
        edits += CREATED
        known[first.version.fingerprint()] = setOf(CREATED)
        val phones = List(PHONES) { Phone("phone-$it", it in olderBuilds, trail, first.version) }
        repeat(STEPS) { step ->
            val phone = phones.random(random)
            when (random.nextInt(if (deleting) ACTIONS + 1 else ACTIONS)) {
                0 -> phone.cut(trail.distanceMeters - step - 1)
                1, 2 -> phone.measure(random)
                3 -> phone.fill(random)
                4 -> phone.rename("Name $step")
                5 -> phone.list()
                ACTIONS -> phone.delete()
                else -> phone.upload()
            }
        }
        // An older build can bring the hike back once more before a newer one settles it.
        repeat(SETTLING) {
            for (phone in phones.shuffled(random)) {
                phone.list()
                phone.upload()
            }
        }
        val settled = files.single()
        for (phone in phones) {
            assertWithMessage(phone.name).that(phone.hike).isEqualTo(settled.hike)
            phone.list()
            phone.upload()
        }
        // Nothing is left to publish once every phone has the same hike.
        assertWithMessage("files").that(files).containsExactly(settled)
        return phones
    }

    private inner class Phone(
        val name: String,
        private val older: Boolean,
        var hike: ArchivedHike?,
        private var version: DriveVersion
    ) {
        private var seen = setOf(CREATED)
        private var listed: List<DriveHike>? = null

        fun cut(length: Double) {
            val before = hike ?: return
            cuts[length] = seen
            saw(length.toString())
            hike = before.copy(
                distanceMeters = length,
                surfaceMetersByCategory = emptyMap(),
                difficultyMetersByGrade = emptyMap()
            )
        }

        fun rename(to: String) {
            hike = hike?.copy(customName = to) ?: return
            saw(to)
        }

        private fun saw(edit: String) {
            edits += edit
            seen = seen + edit
        }

        fun delete() {
            if (hike == null) return
            hike = null
            deletions += seen
        }

        fun measure(random: Random) {
            val before = hike?.takeIf { it.surfaceMetersByCategory.isEmpty() } ?: return
            hike = before.copy(
                surfaceMetersByCategory = mapOf("gravel" to 1.0 + random.nextInt(99)),
                difficultyMetersByGrade = mapOf("t1" to 1.0 + random.nextInt(99))
            )
        }

        fun fill(random: Random) {
            val before = hike?.takeIf { line -> line.route.all { it.elevationMeters == null } } ?: return
            hike = before.copy(route = before.route.map { it.copy(elevationMeters = random.nextInt(999).toDouble()) })
        }

        fun list() {
            listed = files.toList()
        }

        fun upload() {
            val remote = listed ?: return
            listed = null
            val joined = if (older) {
                DriveHike.merge((remote + listOfNotNull(change())).distinctBy { it.version })
            } else {
                // A deletion also covers values that an older build published for the hike deleted here.
                val derived = remote.singleOrNull()?.takeIf { hike == null && it.onlyDerivedSince(version) }
                DriveHike.settle(remote, derived?.let { record(it.version) } ?: change(), name)
            }
            seen = remote.fold(seen) { all, file -> all + known.getValue(file.version.fingerprint()) }
            if (joined !in remote) {
                files += codec.decode(trail.id, codec.encode(joined))
                known[joined.version.fingerprint()] = seen
            }
            files.removeAll { it in remote && it != joined }
            hike = joined.hike
            version = DriveVersion.decode(joined.version.checkpoint())
        }

        private fun record(base: DriveVersion) = DriveHike.changed(trail.id, hike, base, name)

        private fun change(): DriveHike? {
            val record = record(version)
            if (record.version == version) return null
            return if (older) record.asStampedByAnOlderBuild() else record
        }

        /** Older builds gave every change of the line the order of an edit, by their usual writer. */
        private fun DriveHike.asStampedByAnOlderBuild(): DriveHike {
            val base = this@Phone.version
            val edit = if (derivedWriter(name).let { version.clock[it] != base.clock[it] }) {
                checkNotNull(version.asOtherWriter(base))
            } else {
                version
            }
            val line = edit.parts[HikePart.TRAIL] ?: return this
            val stamp = if (line.digest == base.parts[HikePart.TRAIL]?.digest) {
                line
            } else {
                line.copy(order = edit.clock.values.sum())
            }
            return copy(version = edit.copy(parts = edit.parts + (HikePart.TRAIL to stamp)))
        }
    }

    private companion object {
        const val RUNS = 300
        const val PHONES = 3
        const val STEPS = 14
        const val ACTIONS = 9
        const val SETTLING = 3
        const val CREATED = "created"
    }
}
