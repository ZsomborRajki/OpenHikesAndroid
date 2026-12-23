package app.openhikes.wear.ui

import androidx.compose.runtime.saveable.SaverScope
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WatchMapPoint
import app.openhikes.core.model.WatchTrailMap
import app.openhikes.wear.trail.watchTrail
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailMapCameraTest {
    private val map = WatchTrailMap(watchTrail())
    private val camera = TrailMapCamera(map)
    private val hiker = map.place(GeoCoordinate(46.01, 8.001))

    @Test
    fun itOpensOnTheWholeTrailAndTheButtonGoesToTheHikerAndBack() {
        assertThat(camera.window(hiker)).isEqualTo(map.overviewWindow)
        assertThat(camera.placements(camera.window(hiker), reach = 1.0).map { it.square }).isEqualTo(map.overview)

        assertThat(camera.action(hasHiker = true)).isEqualTo(TrailMapAction.FOLLOW_LOCATION)
        camera.perform(TrailMapAction.FOLLOW_LOCATION)
        assertThat(camera.window(hiker).center).isEqualTo(hiker)
        assertThat(camera.window(hiker).radius).isEqualTo(map.closeUpRadius)

        assertThat(camera.action(hasHiker = true)).isEqualTo(TrailMapAction.SHOW_WHOLE_TRAIL)
        camera.perform(TrailMapAction.SHOW_WHOLE_TRAIL)
        assertThat(camera.window(hiker)).isEqualTo(map.overviewWindow)
    }

    @Test
    fun aTrailNobodyFollowsIsLookedAtFromItsStart() {
        assertThat(camera.action(hasHiker = false)).isEqualTo(TrailMapAction.ZOOM_IN)
        camera.perform(TrailMapAction.ZOOM_IN)
        assertThat(camera.window(hiker = null).center).isEqualTo(map.points.first())

        camera.drag(hiker = null, x = 0.0, y = 1e-6)
        assertThat(camera.action(hasHiker = false)).isEqualTo(TrailMapAction.SHOW_WHOLE_TRAIL)
    }

    @Test
    fun aDragLeavesTheHikerAndTheButtonReturnsToThem() {
        camera.perform(TrailMapAction.FOLLOW_LOCATION)

        camera.drag(hiker, x = 2e-6, y = -1e-6)
        camera.drag(hiker, x = 2e-6, y = 0.0)

        val walkedOn = WatchMapPoint(hiker.x + 1e-5, hiker.y)
        assertThat(camera.look).isEqualTo(TrailMapLook.MOVED)
        assertThat(camera.window(walkedOn).center.x).isWithin(1e-12).of(hiker.x - 4e-6)
        assertThat(camera.window(walkedOn).center.y).isWithin(1e-12).of(hiker.y + 1e-6)

        assertThat(camera.action(hasHiker = true)).isEqualTo(TrailMapAction.FOLLOW_LOCATION)
        camera.perform(TrailMapAction.FOLLOW_LOCATION)
        assertThat(camera.window(walkedOn).center).isEqualTo(walkedOn)
    }

    @Test
    fun theWholeTrailStaysPutAndACloseUpCannotBeLostOffTheTrail() {
        camera.drag(hiker, x = 1.0, y = 1.0)
        assertThat(camera.look).isEqualTo(TrailMapLook.WHOLE_TRAIL)

        camera.perform(TrailMapAction.FOLLOW_LOCATION)
        camera.drag(hiker, x = 1.0, y = 1.0)

        val (middle, reach) = map.overviewWindow
        assertThat(camera.window(hiker).center).isEqualTo(WatchMapPoint(middle.x - reach, middle.y - reach))
    }

    @Test
    fun theViewComesBackAsItWasLeft() {
        camera.perform(TrailMapAction.FOLLOW_LOCATION)
        camera.drag(hiker, x = 2e-6, y = 0.0)
        val saver = TrailMapCamera.saver(map)

        val saved = with(saver) { SaverScope { true }.save(camera) }
        val restored = checkNotNull(saver.restore(checkNotNull(saved)))

        assertThat(restored.look).isEqualTo(TrailMapLook.MOVED)
        assertThat(restored.window(hiker)).isEqualTo(camera.window(hiker))
    }
}
