package app.openhikes.core.ui.testing

/**
 * Semantic tags of hikes other hikers published and what a hiker can do about them (Report, Block,
 * and Settings → Blocked), beside [OpenHikesTestTags].
 */
object PublishedHikeTestTags {
    const val COMMUNITY_HIKE_GONE = "community-hike-gone"
    const val COMMUNITY_PREVIEW_CREDIT = "community-preview-credit"
    const val COMMUNITY_PREVIEW_MORE = "community-preview-more"
    const val COMMUNITY_REPORT_BUTTON = "community-report-button"
    const val COMMUNITY_BLOCK_BUTTON = "community-block-button"
    const val COMMUNITY_BLOCK_CONFIRM = "community-block-confirm"
    const val COMMUNITY_REPORT_FALLBACK = "community-report-fallback"
    const val COMMUNITY_PHOTO_MORE = "community-photo-more"
    const val SETTINGS_BLOCKED_SECTION = "settings-blocked"
    const val SETTINGS_UNBLOCK_EVERYONE = "settings-unblock-everyone"
    const val SETTINGS_UNBLOCK_EVERYONE_CONFIRM = "settings-unblock-everyone-confirm"

    fun settingsUnblockHiker(authorId: String): String = "settings-unblock-$authorId"
}
