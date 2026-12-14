package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecentHikeShortcutsTest {
    private val thumsee = HikeId("thumsee")
    private val ridge = HikeId("ridge")
    private val lake = HikeId("lake")

    @Test
    fun openingAHikeMovesItToTheFrontAndKeepsOnlyTheNewestTwo() {
        val first = RecentHikeShortcuts.afterOpening(recent = emptyList(), opened = thumsee)
        val second = RecentHikeShortcuts.afterOpening(recent = first, opened = ridge)
        val third = RecentHikeShortcuts.afterOpening(recent = second, opened = lake)
        val reopened = RecentHikeShortcuts.afterOpening(recent = third, opened = ridge)

        assertThat(first).containsExactly(thumsee)
        assertThat(second).containsExactly(ridge, thumsee).inOrder()
        assertThat(third).containsExactly(lake, ridge).inOrder()
        assertThat(reopened).containsExactly(ridge, lake).inOrder()
    }

    @Test
    fun shortcutIdsRoundTripAndForeignIdsAreNotHikes() {
        val id = RecentHikeShortcuts.shortcutId(thumsee)

        assertThat(RecentHikeShortcuts.hikeIdOf(id)).isEqualTo(thumsee)
        assertThat(RecentHikeShortcuts.hikeIdOf("record_hike")).isNull()
        assertThat(RecentHikeShortcuts.hikeIdOf("hike/")).isNull()
        assertThat(RecentHikeShortcut(thumsee, "Thumsee Loop").deepLinkUri).isEqualTo("openhikes://hike/thumsee")
    }

    @Test
    fun resolvingDropsDeletedAndRecordingHikesAndFollowsRenames() {
        val library = listOf(
            summary(thumsee, title = "Thumsee Loop", customName = "Evening Thumsee"),
            summary(ridge, title = "Ridge Path", isRecording = true),
            summary(lake, title = " ")
        )

        val shortcuts = RecentHikeShortcuts.resolve(
            recent = listOf(HikeId("deleted"), ridge, thumsee, lake),
            library = library,
            fallbackLabel = "Hike"
        )

        assertThat(shortcuts).containsExactly(
            RecentHikeShortcut(thumsee, "Evening Thumsee"),
            RecentHikeShortcut(lake, "Hike")
        ).inOrder()
    }

    private fun summary(id: HikeId, title: String, customName: String? = null, isRecording: Boolean = false) =
        HikeSummary(
            id = id,
            title = title,
            customName = customName,
            distanceMeters = 4_200.0,
            dateEpochMillis = 1_750_000_000_000L,
            isRecording = isRecording
        )
}
