package app.openhikes.feature.community

import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.data.PhotoShareRepository
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.ui.share.PhotoShareSheet
import java.io.FileNotFoundException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private val ShareDialogTouchTarget = 48.dp

/**
 * What a Community photo's Share hands to the share sheet.
 *
 * [text] is the message: the photo's Commons credit (who took it, its license, its page and the
 * license's link, built by [PhotoShareRepository.creditText]), or its page alone should the credit
 * hold nothing else. It is the same with the picture or without it, and the same a saved hike's
 * gallery sends for the photo.
 */
sealed interface CommunityPhotoShare {
    val text: String

    /** A copy of the picture of its own, readable after the Community screens close. */
    data class Picture(val prepared: PreparedSharePhoto, override val text: String) : CommunityPhotoShare

    /**
     * Only the credit and its links, for a picture that is not on the device and could not be
     * fetched, such as out of signal. The share sheet's preview says it is a link, so the hiker is
     * not left to think the photo went.
     */
    data class Link(override val text: String) : CommunityPhotoShare
}

/**
 * State of a Community photo's Share: the share waiting for the share sheet, whether one is being
 * prepared, and whether the last one failed, which the screen shows until it is dismissed.
 */
data class CommunityPhotoShareState(
    val pending: CommunityPhotoShare? = null,
    val isPreparing: Boolean = false,
    val hasFailed: Boolean = false
)

/**
 * Prepares a Community photo's Share in its screen's ViewModel, so a rotation while the copy is
 * written still opens the share sheet once.
 *
 * The picture goes as a copy in the share cache ([PhotoShareRepository.prepareCommonsPhoto]),
 * never the file the preview or the area search downloaded it into, since closing the preview or
 * searching another area deletes that file, perhaps before the app the hiker chose has read it.
 * A tap while a share is being prepared or waits for the sheet is ignored, so a double tap opens
 * one sheet.
 */
internal class CommunityPhotoSharer(
    private val scope: CoroutineScope,
    private val sessionStore: CommunitySessionStore,
    private val photoShareRepository: PhotoShareRepository
) {
    private val stateFlow = MutableStateFlow(CommunityPhotoShareState())
    val state: StateFlow<CommunityPhotoShareState> = stateFlow.asStateFlow()

    fun share(photo: CommonsTrailPhoto) {
        val current = stateFlow.value
        if (current.isPreparing || current.pending != null) return
        stateFlow.value = current.copy(isPreparing = true, hasFailed = false)
        scope.launch {
            val resolved = sessionStore.ensureUsableAreaPhoto(photo) ?: photo
            val text = photoShareRepository.creditText(photo.credit) ?: photo.credit.license.sourceUrl
            val result = photoShareRepository.prepareCommonsPhoto(resolved)
            stateFlow.update { state ->
                result.fold(
                    onSuccess = { prepared ->
                        state.copy(isPreparing = false, pending = CommunityPhotoShare.Picture(prepared, text))
                    },
                    onFailure = { error ->
                        if (error is FileNotFoundException) {
                            state.copy(isPreparing = false, pending = CommunityPhotoShare.Link(text))
                        } else {
                            state.copy(isPreparing = false, hasFailed = true)
                        }
                    }
                )
            }
        }
    }

    /** The share sheet opened, or could not be opened ([opened] false), which shows the failure. */
    fun onShareSheetResult(opened: Boolean) {
        stateFlow.update { it.copy(pending = null, hasFailed = it.hasFailed || !opened) }
    }

    fun dismissFailure() {
        stateFlow.update { it.copy(hasFailed = false) }
    }
}

/**
 * Opens the share sheet for [state]'s pending share and shows a failed share, for a Community
 * photo screen's route.
 */
@Composable
internal fun CommunityPhotoShareEffects(
    state: CommunityPhotoShareState,
    onShareSheetResult: (opened: Boolean) -> Unit,
    onDismissFailure: () -> Unit
) {
    val context = LocalContext.current
    val title = stringResource(R.string.community_photo_share)
    val linkTitle = stringResource(R.string.community_photo_share_link_title)
    LaunchedEffect(state.pending) {
        val pending = state.pending ?: return@LaunchedEffect
        val opened = when (pending) {
            is CommunityPhotoShare.Picture -> PhotoShareSheet.open(
                context = context,
                file = pending.prepared.file,
                displayName = pending.prepared.displayName,
                mimeType = pending.prepared.mimeType,
                chooserTitle = title,
                text = pending.text
            )

            is CommunityPhotoShare.Link -> PhotoShareSheet.openText(
                context = context,
                text = pending.text,
                chooserTitle = title,
                previewTitle = linkTitle
            )
        }
        onShareSheetResult(opened)
    }
    if (state.hasFailed) {
        AlertDialog(
            onDismissRequest = onDismissFailure,
            text = { Text(text = stringResource(R.string.community_photo_share_failed)) },
            confirmButton = {
                TextButton(
                    onClick = onDismissFailure,
                    modifier = Modifier.defaultMinSize(minHeight = ShareDialogTouchTarget)
                ) {
                    Text(text = stringResource(R.string.community_photo_close))
                }
            }
        )
    }
}
