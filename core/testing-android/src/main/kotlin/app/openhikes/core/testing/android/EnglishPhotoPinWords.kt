package app.openhikes.core.testing.android

import app.openhikes.core.ui.format.PhotoPinWords

/**
 * The English sentences of `:core:ui`'s `values/strings.xml` (`photo_pin_*`, `photo_strip_tile_*`),
 * for view model tests that run without Android resources. `PhotoPresentationFormatterTest` keeps
 * the two in step.
 */
object EnglishPhotoPinWords : PhotoPinWords {
    override fun photoTaken(timestamp: String): String = "Photo taken $timestamp"

    override fun photosTakenHere(count: Int, timestamp: String): String = if (count == 1) {
        "1 photo taken here, on $timestamp"
    } else {
        "$count photos taken here, first on $timestamp"
    }

    override fun firstOfPhotosTakenHere(count: Int): String = if (count == 1) {
        "First of 1 photo taken here"
    } else {
        "First of $count photos taken here"
    }

    override fun openPhotoTaken(timestamp: String): String = "Open photo taken $timestamp"

    override fun openFirstOfPhotosTaken(count: Int, timestamp: String): String =
        "Open photo taken $timestamp, first of $count taken here"

    override fun placeOnly(label: String): String = "$label, no photo in the file"

    override fun stripTile(number: Int, total: Int, isPinned: Boolean): String =
        "Photo $number of $total, ${if (isPinned) "pinned to the trail" else "not pinned to the trail"}"
}
