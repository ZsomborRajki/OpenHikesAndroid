package app.openhikes.core.ui.testing

/** Semantic tags of the photos Make a Trail finds near a draft, beside [OpenHikesTestTags]. */
object TrailPhotoTestTags {
    const val TRAIL_DRAFT_PHOTO_PIN = "trail-draft-photo-pin"
    const val TRAIL_DRAFT_PHOTO_GROUP = "trail-draft-photo-group"
    const val TRAIL_MAKER_PHOTOS_CHIP = "trail-maker-photos-chip"
    const val TRAIL_PLACE_PHOTO = "trail-place-photo"
    const val TRAIL_PLACE_PHOTO_CREDIT = "trail-place-photo-credit"
    const val TRAIL_PLACE_PHOTO_PREVIOUS = "trail-place-photo-previous"
    const val TRAIL_PLACE_PHOTO_NEXT = "trail-place-photo-next"

    fun trailMakerFoundPhoto(groupId: String): String = "trail-maker-found-photo-$groupId"
}
