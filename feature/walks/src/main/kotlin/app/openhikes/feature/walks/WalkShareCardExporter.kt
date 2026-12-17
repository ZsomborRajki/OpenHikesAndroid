package app.openhikes.feature.walks

import android.content.Context
import android.graphics.Bitmap
import androidx.core.content.ContextCompat
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WalkShareElevationShape
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareGround
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkShareRouteShape
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Seam rendering a walk share card off the main thread and writing a `FileProvider`-backed JPEG
 * ready for Android's share sheet.
 */
interface WalkShareCardExporter {
    suspend fun export(request: WalkShareExportRequest): Result<PreparedSharePhoto>
}

/**
 * Snapshot passed to [WalkShareCardExporter.export].
 */
data class WalkShareExportRequest(
    val photo: Bitmap,
    val figures: WalkShareFigures,
    val shape: WalkShareRouteShape,
    val tintColorArgb: Int,
    val layout: WalkShareLayout,
    val photoFrame: WalkSharePhotoFrame,
    val distanceUnit: DistanceUnit,
    val showsRoute: Boolean = true,
    val elevation: WalkShareElevationShape = WalkShareElevationShape.Empty,
    val ground: WalkShareGround? = null
)

internal class DefaultWalkShareCardExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : WalkShareCardExporter {
    override suspend fun export(request: WalkShareExportRequest): Result<PreparedSharePhoto> = try {
        val captions = WalkShareFormatting.captionMap(context)
        val wordmark = context.getString(R.string.walk_share_wordmark)
        val icon = ContextCompat.getDrawable(context, OpenHikesIcons.AppMark)
        val jpegBytes = withContext(defaultDispatcher) {
            WalkShareCardRenderer.renderJpeg(
                WalkShareRenderInput(
                    photo = request.photo,
                    figures = request.figures,
                    shape = request.shape,
                    tintColorArgb = request.tintColorArgb,
                    layout = request.layout,
                    photoFrame = request.photoFrame,
                    distanceUnit = request.distanceUnit,
                    statCaptions = captions,
                    wordmarkText = wordmark,
                    wordmarkIcon = icon,
                    showsRoute = request.showsRoute,
                    elevation = request.elevation,
                    ground = request.ground
                )
            )
        } ?: throw IOException("Unable to render walk share card")

        currentCoroutineContext().ensureActive()
        val prepared = withContext(ioDispatcher) {
            val shareDir = File(context.cacheDir, SHARE_CACHE_DIR).apply { mkdirs() }
            val displayName = GpxExporter.shareCardFileName(
                hikeTitle = request.figures.title,
                walkedAtEpochMillis = request.figures.startedAtEpochMillis
            )
            val target = File(shareDir, "walk-share-${UUID.randomUUID()}.jpeg")
            target.writeBytes(jpegBytes)
            PreparedSharePhoto(file = target, displayName = displayName)
        }
        Result.success(prepared)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: IOException) {
        Result.failure(error)
    } catch (error: IllegalArgumentException) {
        Result.failure(error)
    } catch (error: IllegalStateException) {
        Result.failure(error)
    }

    private companion object {
        const val SHARE_CACHE_DIR = "shared_photos"
    }
}
