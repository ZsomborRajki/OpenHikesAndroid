package app.openhikes.feature.photos

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.graphics.createBitmap
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.LibraryPhotoMatch
import app.openhikes.core.model.PhotoLibraryAsset
import app.openhikes.core.model.PhotoMatchEvidence
import app.openhikes.core.model.PhotoUnavailableReason
import com.android.tools.screenshot.PreviewTest
import java.time.ZoneId

private val PreviewHikeId = HikeId("preview-hike")

private val SampleAnchoredPhoto = HikePhoto(
    id = "preview-photo-1",
    hikeId = PreviewHikeId,
    capturedAtEpochMillis = 1_750_000_000_000L,
    coordinate = GeoCoordinate(47.7195, 12.8320),
    importedAuthorName = "Bavarian Hiker",
    license = HikePhotoLicense(
        name = "CC BY-SA 4.0",
        url = "https://creativecommons.org/licenses/by-sa/4.0/",
        sourceUrl = "https://commons.wikimedia.org/wiki/File:Thumsee.jpg"
    )
)

private val SampleSecondPhoto = HikePhoto(
    id = "preview-photo-2",
    hikeId = PreviewHikeId,
    capturedAtEpochMillis = 1_750_000_600_000L,
    coordinate = GeoCoordinate(47.7212, 12.8330)
)

private fun sampleMatches(): List<LibraryPhotoMatch> = listOf(
    LibraryPhotoMatch(
        asset = PhotoLibraryAsset(
            localIdentifier = "preview-asset-1",
            createdAtEpochMillis = 1_750_000_030_000L,
            coordinate = GeoCoordinate(47.7191, 12.8319)
        ),
        coordinate = GeoCoordinate(47.7191, 12.8319),
        evidence = PhotoMatchEvidence.TIME_AND_PLACE,
        secondsFromFix = 0.0
    ),
    LibraryPhotoMatch(
        asset = PhotoLibraryAsset(
            localIdentifier = "preview-asset-2",
            createdAtEpochMillis = 1_750_000_090_000L,
            coordinate = GeoCoordinate(47.7205, 12.8326)
        ),
        coordinate = GeoCoordinate(47.7205, 12.8326),
        evidence = PhotoMatchEvidence.TIME,
        secondsFromFix = 12.0
    ),
    LibraryPhotoMatch(
        asset = PhotoLibraryAsset(
            localIdentifier = "preview-asset-3",
            createdAtEpochMillis = 1_750_000_150_000L,
            coordinate = GeoCoordinate(47.7215, 12.8335)
        ),
        coordinate = GeoCoordinate(47.7215, 12.8335),
        evidence = PhotoMatchEvidence.TIME_AND_PLACE,
        secondsFromFix = 0.0
    )
)

@PreviewTest
@Preview(name = "Photo Viewer Unavailable Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PhotoViewerUnavailableDarkPreview() {
    OpenHikesTheme(darkTheme = true, dynamicColor = false) {
        Surface {
            HikePhotoViewerScreen(
                uiState = HikePhotoViewerUiState(
                    hikeTitle = "Thumsee Loop",
                    photos = listOf(SampleAnchoredPhoto, SampleSecondPhoto),
                    currentPhotoId = SampleAnchoredPhoto.id,
                    shareablePhotoIds = emptySet()
                ),
                loadPageContent = { PhotoPageContent.Unavailable(PhotoUnavailableReason.NOT_ON_THIS_DEVICE) },
                onAction = {},
                onBack = {},
                onOpenUrl = {}
            )
        }
    }
}

@PreviewTest
@Preview(name = "Photo Viewer Loaded Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PhotoViewerLoadedDarkPreview() {
    LoadedPhotoViewerPreview(currentPhoto = SampleSecondPhoto)
}

@PreviewTest
@Preview(name = "Photo Viewer Loaded Landscape Dark", showBackground = true, widthDp = 800, heightDp = 400)
@Composable
fun PhotoViewerLoadedLandscapeDarkPreview() {
    LoadedPhotoViewerPreview(currentPhoto = SampleAnchoredPhoto)
}

/**
 * The viewer is black with white and light red controls in either theme; the light one pins that it
 * never takes the sheet's colors.
 */
@PreviewTest
@Preview(name = "Photo Viewer Loaded Commons Copy Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PhotoViewerLoadedCommonsCopyLightPreview() {
    LoadedPhotoViewerPreview(currentPhoto = SampleAnchoredPhoto, darkTheme = false)
}

@PreviewTest
@Preview(name = "Photo Viewer Loaded Landscape Light", showBackground = true, widthDp = 800, heightDp = 400)
@Composable
fun PhotoViewerLoadedLandscapeLightPreview() {
    LoadedPhotoViewerPreview(currentPhoto = SampleSecondPhoto, darkTheme = false)
}

/** At 200% the Commons copy's credit puts its license link under the source once they do not fit side by side. */
@PreviewTest
@Preview(
    name = "Photo Viewer Loaded Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun PhotoViewerLoadedLargeFontPreview() {
    LoadedPhotoViewerPreview(currentPhoto = SampleAnchoredPhoto)
}

/** A tap on the photo clears both bars away, leaving the photo alone on black. */
@PreviewTest
@Preview(name = "Photo Viewer Bars Hidden Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PhotoViewerBarsHiddenDarkPreview() {
    LoadedPhotoViewerPreview(currentPhoto = SampleSecondPhoto, barsInitiallyVisible = false)
}

/** The picture is still being read from disk. */
@PreviewTest
@Preview(name = "Photo Viewer Loading Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PhotoViewerLoadingDarkPreview() {
    PhotoViewerPagePreview(darkTheme = true, page = PhotoPageContent.Loading)
}

/** A photo on disk that cannot be read offers Try Again and Remove Photo. */
@PreviewTest
@Preview(name = "Photo Viewer Unreadable Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PhotoViewerUnreadableLightPreview() {
    PhotoViewerPagePreview(
        darkTheme = false,
        page = PhotoPageContent.Unavailable(PhotoUnavailableReason.UNREADABLE)
    )
}

/** In the dark theme Delete and Remove Photo keep the light red that reads on the viewer's black. */
@PreviewTest
@Preview(name = "Photo Viewer Unreadable Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PhotoViewerUnreadableDarkPreview() {
    PhotoViewerPagePreview(
        darkTheme = true,
        page = PhotoPageContent.Unavailable(PhotoUnavailableReason.UNREADABLE)
    )
}

/** Try Again on a Commons copy whose picture is gone from the device is downloading it again. */
@PreviewTest
@Preview(name = "Photo Viewer Downloading Again Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PhotoViewerDownloadingAgainDarkPreview() {
    PhotoViewerPagePreview(
        darkTheme = true,
        page = PhotoPageContent.Unavailable(PhotoUnavailableReason.NOT_DOWNLOADED),
        currentPhoto = SampleAnchoredPhoto,
        downloading = true
    )
}

/** Delete asks before the photo goes. */
@PreviewTest
@Preview(name = "Photo Viewer Delete Dialog Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PhotoViewerDeleteDialogLightPreview() {
    LoadedPhotoViewerPreview(
        currentPhoto = SampleSecondPhoto,
        darkTheme = false,
        pendingDelete = PendingPhotoDeletion(hikeId = PreviewHikeId, photoId = SampleSecondPhoto.id)
    )
}

/**
 * The same notice at 200% on a landscape phone: it keeps clear of the top bar and the credit bar
 * and scrolls between them, so Remove Photo never runs under the credit.
 */
@PreviewTest
@Preview(
    name = "Photo Viewer Unreadable Landscape Large Font 200%",
    showBackground = true,
    widthDp = 800,
    heightDp = 400,
    fontScale = 2.0f
)
@Composable
fun PhotoViewerUnreadableLandscapeLargeFontPreview() {
    PhotoViewerPagePreview(
        darkTheme = true,
        page = PhotoPageContent.Unavailable(PhotoUnavailableReason.UNREADABLE),
        hikeTitle = "Thumsee and Ristfeuchthorn Loop from Bad Reichenhall"
    )
}

/** The hiker's own photo is dated under the hike's title; a Commons copy links its source and license. */
@Composable
private fun LoadedPhotoViewerPreview(
    currentPhoto: HikePhoto,
    darkTheme: Boolean = true,
    barsInitiallyVisible: Boolean = true,
    pendingDelete: PendingPhotoDeletion? = null
) {
    val picture = remember { previewLakePicture() }
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            HikePhotoViewerScreen(
                uiState = HikePhotoViewerUiState(
                    hikeTitle = "Thumsee Loop",
                    photos = listOf(SampleAnchoredPhoto, SampleSecondPhoto),
                    currentPhotoId = currentPhoto.id,
                    shareablePhotoIds = setOf(SampleAnchoredPhoto.id, SampleSecondPhoto.id),
                    pendingDelete = pendingDelete
                ),
                loadPageContent = { PhotoPageContent.Loading },
                onAction = {},
                onBack = {},
                onOpenUrl = {},
                zoneId = ZoneId.of("UTC"),
                decodedPhotos = mapOf(SampleAnchoredPhoto.id to picture, SampleSecondPhoto.id to picture),
                barsInitiallyVisible = barsInitiallyVisible
            )
        }
    }
}

/**
 * [currentPhoto], by default the hiker's own second photo, with [page] in place of its picture;
 * [downloading] has its picture being downloaded again.
 */
@Composable
private fun PhotoViewerPagePreview(
    darkTheme: Boolean,
    page: PhotoPageContent,
    hikeTitle: String = "Thumsee Loop",
    currentPhoto: HikePhoto = SampleSecondPhoto,
    downloading: Boolean = false
) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            HikePhotoViewerScreen(
                uiState = HikePhotoViewerUiState(
                    hikeTitle = hikeTitle,
                    photos = listOf(SampleAnchoredPhoto, SampleSecondPhoto),
                    currentPhotoId = currentPhoto.id,
                    shareablePhotoIds = setOf(currentPhoto.id),
                    downloadingPhotoIds = if (downloading) setOf(currentPhoto.id) else emptySet()
                ),
                loadPageContent = { page },
                onAction = {},
                onBack = {},
                onOpenUrl = {},
                zoneId = ZoneId.of("UTC")
            )
        }
    }
}

/**
 * A lake below two peaks, drawn opaque in level-edged bands only, so the golden renders the same
 * on every machine.
 */
private fun previewLakePicture(): ImageBitmap {
    val bitmap = createBitmap(1200, 800, Bitmap.Config.RGB_565)
    val canvas = Canvas(bitmap)
    val paint = Paint()
    fun band(color: Long, left: Int, top: Int, right: Int, bottom: Int) {
        paint.color = color.toInt()
        canvas.drawRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), paint)
    }
    band(0xFF8FC3E6, 0, 0, 1200, 520)
    band(0xFFF6D57A, 960, 80, 1040, 160)
    band(0xFF6B7B8C, 80, 300, 620, 520)
    band(0xFF7D8D9E, 200, 220, 500, 300)
    band(0xFFF2F4F6, 290, 160, 410, 220)
    band(0xFF55657A, 560, 340, 1140, 520)
    band(0xFF65758A, 700, 260, 1000, 340)
    band(0xFF2E6A8A, 0, 520, 1200, 640)
    band(0xFF3F7A33, 0, 640, 1200, 800)
    return bitmap.asImageBitmap()
}

@PreviewTest
@Preview(name = "Photo Discovery Results Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PhotoDiscoveryResultsLightPreview() {
    val matches = sampleMatches()
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            PhotoDiscoveryScreen(
                uiState = PhotoDiscoveryUiState(
                    phase = PhotoDiscoveryPhase.Results(
                        matches = matches,
                        selectedIds = setOf("preview-asset-1", "preview-asset-2")
                    )
                ),
                loadThumbnailBytes = { null },
                onAction = {},
                onDone = {},
                onOpenAppSettings = {}
            )
        }
    }
}

@PreviewTest
@Preview(name = "Photo Discovery Limited Results Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PhotoDiscoveryLimitedResultsDarkPreview() {
    val matches = sampleMatches()
    OpenHikesTheme(darkTheme = true, dynamicColor = false) {
        Surface {
            PhotoDiscoveryScreen(
                uiState = PhotoDiscoveryUiState(
                    phase = PhotoDiscoveryPhase.Results(
                        matches = matches,
                        selectedIds = setOf("preview-asset-1", "preview-asset-3"),
                        isLimitedAccess = true
                    )
                ),
                loadThumbnailBytes = { null },
                onAction = {},
                onDone = {},
                onOpenAppSettings = {}
            )
        }
    }
}

@PreviewTest
@Preview(name = "Photo Discovery Empty Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun PhotoDiscoveryEmptyDarkPreview() {
    OpenHikesTheme(darkTheme = true, dynamicColor = false) {
        Surface {
            PhotoDiscoveryScreen(
                uiState = PhotoDiscoveryUiState(
                    phase = PhotoDiscoveryPhase.Empty(isLimitedAccess = true)
                ),
                loadThumbnailBytes = { null },
                onAction = {},
                onDone = {},
                onOpenAppSettings = {}
            )
        }
    }
}

@PreviewTest
@Preview(
    name = "Photo Discovery Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun PhotoDiscoveryLargeFontPreview() {
    val matches = sampleMatches()
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            PhotoDiscoveryScreen(
                uiState = PhotoDiscoveryUiState(
                    phase = PhotoDiscoveryPhase.Results(
                        matches = matches,
                        selectedIds = setOf("preview-asset-1")
                    )
                ),
                loadThumbnailBytes = { null },
                onAction = {},
                onDone = {},
                onOpenAppSettings = {}
            )
        }
    }
}

@PreviewTest
@Preview(
    name = "Photo Discovery Limited Results Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun PhotoDiscoveryLimitedResultsLargeFontPreview() {
    val matches = sampleMatches()
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            PhotoDiscoveryScreen(
                uiState = PhotoDiscoveryUiState(
                    phase = PhotoDiscoveryPhase.Results(
                        matches = matches,
                        selectedIds = setOf("preview-asset-1"),
                        isLimitedAccess = true
                    )
                ),
                loadThumbnailBytes = { null },
                onAction = {},
                onDone = {},
                onOpenAppSettings = {}
            )
        }
    }
}
