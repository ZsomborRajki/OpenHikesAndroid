package app.openhikes.core.ui.navigation

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.Serializable
import org.junit.Test

class OpenHikesNavigatorTest {
    @Serializable
    private data class DummyHikeRoute(val hikeId: String) : OpenHikesRoute

    @Test
    fun navigateAvoidsConsecutiveDuplicatePushAndPopPreservesRoot() {
        val backStack = NavBackStack<NavKey>(MapHomeRoute)
        val navigator = OpenHikesNavigator(backStack)

        assertThat(navigator.canPop).isFalse()
        assertThat(navigator.pop()).isFalse()
        assertThat(navigator.currentRoute).isEqualTo(MapHomeRoute)

        navigator.navigate(SettingsRoute)
        navigator.navigate(SettingsRoute)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, SettingsRoute).inOrder()
        assertThat(navigator.canPop).isTrue()

        assertThat(navigator.pop()).isTrue()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute)
        assertThat(navigator.pop()).isFalse()

        navigator.replaceTop(RecordingRoute)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        navigator.replaceTop(DummyHikeRoute("h-99"))
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, DummyHikeRoute("h-99")).inOrder()
    }

    @Test
    fun removeRoutesMatchingStripsMatchingPushedEntriesAtomically() {
        val backStack = NavBackStack<NavKey>(
            MapHomeRoute,
            DummyHikeRoute("h-1"),
            SettingsRoute,
            DummyHikeRoute("h-1"),
            DummyHikeRoute("h-2")
        )
        val navigator = OpenHikesNavigator(backStack)

        navigator.removeRoutesMatching { route ->
            route is DummyHikeRoute && route.hikeId == "h-1"
        }

        assertThat(backStack.toList())
            .containsExactly(MapHomeRoute, SettingsRoute, DummyHikeRoute("h-2"))
            .inOrder()

        navigator.popToRoot()
        assertThat(backStack.toList()).containsExactly(MapHomeRoute)
    }

    @Test
    fun closeOntoMapClosesTheFullWindowScreenOnceAndRevealsTheMapEachTime() {
        val viewer = CommunityPhotoViewerRoute(ownerKey = "listing-1", startPhotoId = "p1")
        val backStack = NavBackStack<NavKey>(MapHomeRoute, CommunityTrailPreviewRoute("listing-1"), viewer)
        var reveals = 0
        val navigator = OpenHikesNavigator(backStack, onRevealMap = { reveals += 1 })

        navigator.closeOntoMap(viewer)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, CommunityTrailPreviewRoute("listing-1")).inOrder()
        assertThat(reveals).isEqualTo(1)

        // Closed already, by a back gesture meanwhile: the screen beneath stays.
        navigator.closeOntoMap(viewer)
        assertThat(backStack.toList()).containsExactly(MapHomeRoute, CommunityTrailPreviewRoute("listing-1")).inOrder()
        assertThat(reveals).isEqualTo(2)
    }
}
