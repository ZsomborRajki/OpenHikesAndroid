package app.openhikes.core.testing.android

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import app.openhikes.core.map.TrailMapPictureRenderer
import app.openhikes.core.map.TrailMapPictureRequest
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.WalkShareMapLook
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation

/**
 * Deterministic [TrailMapPictureRenderer] for JVM, Robolectric, and Compose tests: never draws a map.
 *
 * By default it gives no picture, as a phone with no map to be had does. With [drawsMaps] it gives
 * a flat picture of the size asked for, pale for a light map and dark for a dark one. With
 * [neverAnswers] it suspends until cancelled, for a time limit; with [gate] it waits for that to
 * complete first.
 */
@Singleton
class FakeTrailMapPictureRenderer @Inject constructor() : TrailMapPictureRenderer {
    private val recorded = CopyOnWriteArrayList<TrailMapPictureRequest>()

    @Volatile
    override var attribution: MapAttribution = MapAttribution.forOpenHikes(showsHikingRoutes = false)

    @Volatile
    var drawsMaps: Boolean = false

    @Volatile
    var neverAnswers: Boolean = false

    @Volatile
    var gate: CompletableDeferred<Unit>? = null

    @Volatile
    var cancellations: Int = 0
        private set

    val requests: List<TrailMapPictureRequest>
        get() = recorded.toList()

    override suspend fun render(request: TrailMapPictureRequest): Bitmap? {
        recorded.add(request)
        try {
            if (neverAnswers) awaitCancellation()
            gate?.await()
        } catch (cancelled: CancellationException) {
            cancellations += 1
            throw cancelled
        }
        if (!drawsMaps) return null
        return createBitmap(request.pixelWidth, request.pixelHeight, Bitmap.Config.RGB_565).apply {
            eraseColor(if (request.look == WalkShareMapLook.DARK) DARK_GROUND else LIGHT_GROUND)
        }
    }

    companion object {
        val LIGHT_GROUND: Int = Color.rgb(0xEE, 0xEB, 0xE3)
        val DARK_GROUND: Int = Color.rgb(0x22, 0x26, 0x2B)
    }
}
