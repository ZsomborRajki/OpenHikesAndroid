package app.openhikes.feature.walks

import android.content.Context
import android.graphics.Bitmap
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.data.PhotoShareRepository
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WalkShareElevationShape
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareGround
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkShareRouteShape
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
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
    val ground: WalkShareGround? = null,
    val mapCredit: String? = null
)

internal class DefaultWalkShareCardExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    private val photoShareRepository: PhotoShareRepository
) : WalkShareCardExporter {
    override suspend fun export(request: WalkShareExportRequest): Result<PreparedSharePhoto> = try {
        val captions = WalkShareFormatting.captionMap(context)
        val untitledHike = context.getString(R.string.walk_share_fallback_hike_title)
        val wordmark = context.getString(R.string.walk_share_wordmark)
        val icon = WalkShareAppMark.create(context)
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
                    untitledHike = untitledHike,
                    wordmarkText = wordmark,
                    wordmarkIcon = icon,
                    showsRoute = request.showsRoute,
                    elevation = request.elevation,
                    ground = request.ground,
                    mapCredit = request.mapCredit
                )
            )
        } ?: throw IOException("Unable to render walk share card")

        currentCoroutineContext().ensureActive()
        val fileName = GpxExporter.shareCardFileName(
            hikeTitle = request.figures.title,
            walkedAtEpochMillis = request.figures.startedAtEpochMillis
        )
        photoShareRepository.prepareImage(fileName = fileName, mimeType = JPEG_MIME, bytes = jpegBytes)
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
        const val JPEG_MIME = "image/jpeg"
    }
}
