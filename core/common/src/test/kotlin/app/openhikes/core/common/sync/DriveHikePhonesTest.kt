package app.openhikes.core.common.sync

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertWithMessage
import kotlin.random.Random
import org.junit.Test

/**
 * Three phones cut, measure, fill, rename and sync one hike in any order, also while another
 * phone is between its listing and its upload. Each cut is a new length, so the length a hike
 * ends with names the edit that won.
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
    private val cuts = mutableMapOf<Double, Set<Double>>()

    /** The cuts each published version had seen, by its fingerprint. */
    private val known = mutableMapOf<String, Set<Double>>()

    @Test
    fun noOrderOfSyncsLosesACutToDerivedValues() {
        for (seed in 1..RUNS) {
            val phones = play(Random(seed), olderBuilds = emptySet())
            val length = checkNotNull(phones.first().hike).distanceMeters
            assertWithMessage("seed $seed kept $length of $cuts")
                .that(cuts.values.none { length in it }).isTrue()
        }
    }

    @Test
    fun aPhoneOnAnOlderBuildStillSettlesWithTheOthers() {
        for (seed in 1..RUNS) play(Random(seed), olderBuilds = setOf(seed % PHONES))
    }

    private fun play(random: Random, olderBuilds: Set<Int>): List<Phone> {
        files.clear()
        cuts.clear()
        val first = DriveHike.changed(trail.id, trail, null, "phone-0")
        files += first
        known.clear()
        known[first.version.fingerprint()] = setOf(trail.distanceMeters)
        val phones = List(PHONES) { Phone("phone-$it", it in olderBuilds, trail, first.version) }
        repeat(STEPS) { step ->
            val phone = phones.random(random)
            when (random.nextInt(ACTIONS)) {
                0 -> phone.cut(trail.distanceMeters - step - 1)
                1, 2 -> phone.measure(random)
                3 -> phone.fill(random)
                4 -> phone.hike = phone.hike.copy(customName = "Name $step")
                5 -> phone.list()
                else -> phone.upload()
            }
        }
        repeat(2) {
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
        var hike: ArchivedHike,
        private var version: DriveVersion
    ) {
        private var seen = setOf(trail.distanceMeters)
        private var listed: List<DriveHike>? = null

        fun cut(length: Double) {
            cuts[length] = seen
            seen = seen + length
            hike = hike.copy(
                distanceMeters = length,
                surfaceMetersByCategory = emptyMap(),
                difficultyMetersByGrade = emptyMap()
            )
        }

        fun measure(random: Random) {
            if (hike.surfaceMetersByCategory.isNotEmpty()) return
            hike = hike.copy(
                surfaceMetersByCategory = mapOf("gravel" to 1.0 + random.nextInt(99)),
                difficultyMetersByGrade = mapOf("t1" to 1.0 + random.nextInt(99))
            )
        }

        fun fill(random: Random) {
            if (hike.route.any { it.elevationMeters != null }) return
            hike = hike.copy(route = hike.route.map { it.copy(elevationMeters = random.nextInt(999).toDouble()) })
        }

        fun list() {
            listed = files.toList()
        }

        fun upload() {
            val remote = listed ?: return
            listed = null
            val joined = DriveHike.merge((remote + listOfNotNull(change())).distinctBy { it.version })
            seen = remote.fold(seen) { all, file -> all + known.getValue(file.version.fingerprint()) }
            if (joined !in remote) {
                files += codec.decode(trail.id, codec.encode(joined))
                known[joined.version.fingerprint()] = seen
            }
            files.removeAll { it in remote && it != joined }
            hike = checkNotNull(joined.hike)
            version = DriveVersion.decode(joined.version.checkpoint())
        }

        private fun change(): DriveHike? {
            val record = DriveHike.changed(trail.id, hike, version, name)
            if (record.version == version) return null
            return if (older) record.asStampedByAnOlderBuild() else record
        }

        /** Older builds gave every change of the line the order of an edit. */
        private fun DriveHike.asStampedByAnOlderBuild(): DriveHike {
            val line = version.parts.getValue(HikePart.TRAIL)
            val before = this@Phone.version.parts.getValue(HikePart.TRAIL)
            val stamp = if (line.digest == before.digest) line else line.copy(order = version.clock.values.sum())
            return copy(version = version.copy(parts = version.parts + (HikePart.TRAIL to stamp)))
        }
    }

    private companion object {
        const val RUNS = 300
        const val PHONES = 3
        const val STEPS = 14
        const val ACTIONS = 9
    }
}
