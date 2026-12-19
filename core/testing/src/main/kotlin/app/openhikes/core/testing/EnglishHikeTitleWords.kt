package app.openhikes.core.testing

import app.openhikes.core.common.HikeTitleWords

/**
 * The English titles of `values/strings.xml` (`hike_title_*` in `:core:data`), for tests that run
 * without Android resources. `AndroidHikeTitleWordsTest` keeps the two in step.
 */
object EnglishHikeTitleWords : HikeTitleWords {
    override fun drawnTrail(madeOn: String): String = "Trail, $madeOn"

    override fun track(number: Int): String = "Track $number"

    override fun fileTrack(stem: String, number: Int): String = "$stem, Track $number"

    override fun importedHike(): String = "Imported Hike"

    override fun restoredHike(): String = "Restored Hike"

    override fun watchHike(recordedOn: String): String = "Watch Hike, $recordedOn"
}
