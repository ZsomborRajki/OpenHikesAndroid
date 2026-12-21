package app.openhikes.feature.walks

import androidx.compose.runtime.snapshots.Snapshot
import app.openhikes.core.model.WalkShareElevationShape
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareWidget
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WalkShareLiveBoxTest {
    @Test
    fun aPinchBeyondTheScaleLimitReusesItsDrawing() {
        val transform = BoxTransform()
        val live = WalkShareLiveBox(
            widget = WalkShareWidget.ROUTE,
            content = WalkShareBoxContent(
                stats = WalkShareStatsContent(title = "", date = null, figures = emptyList(), spoken = ""),
                route = WalkShareRouteShape.Empty,
                elevation = WalkShareElevationShape.Empty,
                layout = WalkShareLayout.Standard,
                tintArgb = 0
            ),
            canvasSize = WalkShareSize(width = 300.0, height = 500.0),
            frames = WalkShareBoxFrames(),
            transform = transform
        )

        Snapshot.withMutableSnapshot { transform.magnification = 4.0 }
        val capped = live.drawing
        assertThat(capped.size.width).isGreaterThan(live.settledDrawing.size.width)

        Snapshot.withMutableSnapshot { transform.magnification = 5.0 }
        assertThat(live.drawing).isSameInstanceAs(capped)

        Snapshot.withMutableSnapshot { transform.magnification = 1.0 }
        assertThat(live.drawing).isSameInstanceAs(live.settledDrawing)
    }
}
