package app.openhikes.shortcuts

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import androidx.test.core.app.ApplicationProvider
import app.openhikes.MainActivity
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.testing.android.FakeHikeRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowShortcutManager

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [RecentHikeShortcutPublisherTest.DisableRecordingShadowShortcutManager::class])
class RecentHikeShortcutPublisherTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val shortcutManager = context.getSystemService(ShortcutManager::class.java)
    private val thumsee = hike("thumsee", "Thumsee Loop")
    private val ridge = hike("ridge", "Ridge Path")
    private val lake = hike("lake", "Lake Shore")

    @Test
    fun openingHikesPublishesTheNewestTwoAsShortcutsThatOpenThemReadOnly() = runTest {
        val claims = MapClaimCoordinator()
        startPublisher(FakeHikeRepository(listOf(thumsee, ridge, lake)), claims)

        open(claims, thumsee)
        open(claims, ridge)
        open(claims, lake)

        val shortcuts = dynamicShortcuts()
        assertThat(shortcuts.map { it.shortLabel.toString() }).containsExactly("Lake Shore", "Ridge Path").inOrder()
        val intent = checkNotNull(shortcuts.first().intent)
        assertThat(intent.component?.className).isEqualTo(MainActivity::class.java.name)
        assertThat(intent.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(intent.dataString).isEqualTo(TrailWidgetDeepLink.hikeUri(lake.id))
        assertThat(TrailWidgetDeepLink.parse(intent.dataString))
            .isEqualTo(TrailWidgetDeepLink.Destination.Hike(lake.id))
        assertThat(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP).isNotEqualTo(0)

        // Reopening an older hike brings it back to the front.
        open(claims, ridge)
        assertThat(dynamicShortcuts().map { it.shortLabel.toString() })
            .containsExactly("Ridge Path", "Lake Shore").inOrder()
    }

    @Test
    fun aHikeBeingRecordedIsNeverOfferedAndDoesNotPushOthersOut() = runTest {
        val claims = MapClaimCoordinator()
        val recordingDraft = hike("draft", "Morning Hike").copy(isRecording = true)
        startPublisher(FakeHikeRepository(listOf(thumsee, ridge, recordingDraft)), claims)

        open(claims, thumsee)
        open(claims, ridge)
        open(claims, recordingDraft)

        assertThat(dynamicShortcuts().map { it.id })
            .containsExactly("hike/ridge", "hike/thumsee").inOrder()
    }

    @Test
    fun renamingAHikeRelabelsItsShortcutAndAPinThatLeftTheRecentList() = runTest {
        val claims = MapClaimCoordinator()
        val repository = FakeHikeRepository(listOf(thumsee, ridge, lake))
        startPublisher(repository, claims)
        open(claims, thumsee)
        open(claims, ridge)
        pinThumseeThenOpenLakeSoThumseeLeavesTheRecentList(claims)

        repository.renameHike(ridge.id, "Ridge at Dawn")
        repository.renameHike(thumsee.id, "Thumsee by Night")
        runCurrent()

        assertThat(dynamicShortcuts().map { it.shortLabel.toString() })
            .containsExactly("Lake Shore", "Ridge at Dawn").inOrder()
        assertThat(pinnedShortcut("hike/thumsee").shortLabel.toString()).isEqualTo("Thumsee by Night")
    }

    @Test
    fun deletingAHikeRemovesItsShortcutAndDisablesItsPin() = runTest {
        val claims = MapClaimCoordinator()
        val repository = FakeHikeRepository(listOf(thumsee, ridge, lake))
        startPublisher(repository, claims)
        open(claims, thumsee)
        open(claims, ridge)
        pinThumseeThenOpenLakeSoThumseeLeavesTheRecentList(claims)

        repository.deleteHike(lake.id)
        runCurrent()
        assertThat(dynamicShortcuts().map { it.id }).containsExactly("hike/ridge")
        assertThat(disabledShortcuts()).isEmpty()

        repository.deleteHike(thumsee.id)
        runCurrent()
        assertThat(disabledShortcuts()).containsExactly(listOf("hike/thumsee") to "This hike was deleted")
    }

    /**
     * A launch whose library could not be opened reads it as empty. That is no evidence any hike was
     * deleted, so no shortcut is removed, relabelled or disabled, and a hike opened from the
     * temporary library takes no real one's place.
     */
    @Test
    fun aLaunchOnTemporaryStorageLeavesEveryShortcutAndPinAsItWas() = runTest {
        val claims = MapClaimCoordinator()
        startPublisher(FakeHikeRepository(listOf(thumsee, ridge, lake)), claims)
        open(claims, thumsee)
        open(claims, ridge)
        pinThumseeThenOpenLakeSoThumseeLeavesTheRecentList(claims)
        val published = dynamicShortcuts().map { it.id to it.shortLabel.toString() }

        val relaunchClaims = MapClaimCoordinator()
        val thisLaunchOnly = hike("saved-this-launch", "Gone At The End Of The Launch")
        startPublisher(
            FakeHikeRepository(listOf(thisLaunchOnly)),
            relaunchClaims,
            libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY }
        )
        open(relaunchClaims, thisLaunchOnly)

        assertThat(dynamicShortcuts().map { it.id to it.shortLabel.toString() }).isEqualTo(published)
        assertThat(disabledShortcuts()).isEmpty()
        assertThat(pinnedShortcut("hike/thumsee").isEnabled).isTrue()
    }

    private fun TestScope.pinThumseeThenOpenLakeSoThumseeLeavesTheRecentList(claims: MapClaimCoordinator) {
        assertThat(shortcutManager.requestPinShortcut(dynamicShortcuts().first { it.id == "hike/thumsee" }, null))
            .isTrue()
        open(claims, lake)
        assertThat(dynamicShortcuts().map { it.id }).doesNotContain("hike/thumsee")
    }

    private fun disabledShortcuts(): List<Pair<List<String>, String>> =
        Shadow.extract<DisableRecordingShadowShortcutManager>(shortcutManager).disabled

    private fun TestScope.startPublisher(
        repository: FakeHikeRepository,
        claims: MapClaimCoordinator,
        libraryStorage: LibraryStorage = LibraryStorage.Durable
    ) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        RecentHikeShortcutPublisher(
            context = context,
            hikeRepository = repository,
            mapClaimCoordinator = claims,
            ioDispatcher = dispatcher,
            applicationScope = backgroundScope,
            libraryStorage = libraryStorage
        ).start()
    }

    private fun TestScope.open(claims: MapClaimCoordinator, hike: Hike) {
        claims.registerClaim(MapClaim(routeKey = "detail-${hike.id.value}", depth = 1, selectedHikeId = hike.id))
        runCurrent()
        claims.releaseClaim("detail-${hike.id.value}")
        runCurrent()
    }

    private fun dynamicShortcuts(): List<ShortcutInfo> = shortcutManager.dynamicShortcuts.sortedBy { it.rank }

    private fun pinnedShortcut(id: String): ShortcutInfo = shortcutManager.pinnedShortcuts.single { it.id == id }

    private fun hike(id: String, title: String) = Hike(
        id = HikeId(id),
        title = title,
        dateEpochMillis = 1_750_000_000_000L,
        distanceMeters = 4_200.0,
        route = listOf(RouteCoordinate(47.63, 12.86), RouteCoordinate(47.632, 12.862))
    )

    /** Notes each disable with its reason, which Robolectric's shortcut manager otherwise drops. */
    @Implements(ShortcutManager::class)
    class DisableRecordingShadowShortcutManager : ShadowShortcutManager() {
        val disabled = mutableListOf<Pair<List<String>, String>>()

        @Implementation
        override fun disableShortcuts(shortcutIds: List<String>, disabledMessage: CharSequence) {
            disabled += shortcutIds to disabledMessage.toString()
            super.disableShortcuts(shortcutIds, disabledMessage)
        }
    }
}
