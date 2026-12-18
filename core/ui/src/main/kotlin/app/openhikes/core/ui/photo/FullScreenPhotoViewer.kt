package app.openhikes.core.ui.photo

import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.R
import app.openhikes.core.ui.components.rememberAssistiveServiceOn
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.launch

private val ViewerTouchTarget = 48.dp
private val FlingVelocity = 1_200.dp
private const val BAR_SCRIM_ALPHA = 0.55f
private const val DETAIL_ALPHA = 0.8f

/**
 * A photo over the whole window, as Google Photos and the iOS app show one: black behind it, a
 * bar of [actions] along the top and [caption] along the foot, both of which a tap on the photo
 * clears and brings back, along with the system bars.
 *
 * Photos turn with a swipe, and each zooms with a pinch or a double tap without fighting the pager:
 * a fitted photo leaves sideways drags to the pager, and a zoomed one pans until its edge shows,
 * after which the next drag turns the page. A drag down on a fitted photo pulls it away from the
 * screen beneath and closes it when let go far enough or flicked; the system back gesture plays
 * the same fade before closing. TalkBack and Switch Access, which cannot pinch, swipe or tap the
 * photo, get zoom, page and bar actions on it instead (see [PhotoPageScope]).
 *
 * The photo draws behind the system bars; the top bar and the caption keep clear of them. [onBack]
 * closes the viewer, from its Back button, a drag down or the back gesture.
 *
 * Without a finger: keyboard focus starts on the photo, where the left and right arrow keys (the
 * other way round in a right-to-left language) turn the page, as they do in the iOS app. Page Up
 * and Page Down turn it from anywhere in the viewer, and Escape closes it. Each turn says which
 * photo is showing to a screen reader. While a screen reader or Switch Access is on
 * ([assistiveServiceOn]), a tap on the photo never clears the bars: whoever taps through one may
 * not see what the tap took away.
 *
 * [onBack] runs once however many ways out the hiker takes at the same moment, such as the Back
 * button tapped while a drag down is still carrying the photo off, so the screen beneath is never
 * closed with it.
 */
@Suppress("LongMethod")
@Composable
fun FullScreenPhotoViewer(
    pagerState: PagerState,
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    caption: PhotoCaption? = null,
    onOpenUrl: (String) -> Unit = {},
    pageKey: ((index: Int) -> Any)? = null,
    backButtonTag: String = OpenHikesTestTags.PHOTO_VIEWER_BACK,
    assistiveServiceOn: Boolean = rememberAssistiveServiceOn(),
    actions: @Composable RowScope.() -> Unit = {},
    pageContent: @Composable PhotoPageScope.(index: Int) -> Unit
) {
    val dismissState = remember { PhotoDismissState() }
    val barSpace = remember { PhotoViewerBarSpace() }
    var barsVisible by rememberSaveable { mutableStateOf(true) }
    val latestOnBack by rememberUpdatedState(onBack)
    var closed by remember { mutableStateOf(false) }
    val currentOnBack: () -> Unit = {
        if (!closed) {
            closed = true
            latestOnBack()
        }
    }
    val pageGestures = rememberPhotoPageGestures(
        dismissState = dismissState,
        onTap = { if (!assistiveServiceOn || !barsVisible) barsVisible = !barsVisible },
        onClose = { currentOnBack() }
    )
    val scope = rememberCoroutineScope()
    val photoFocus = remember { FocusRequester() }
    val turnBy: (Int) -> Unit = { offset ->
        val target = (pagerState.targetPage + offset).coerceIn(0, (pagerState.pageCount - 1).coerceAtLeast(0))
        if (target != pagerState.targetPage) scope.launch { pagerState.animateScrollToPage(target) }
    }
    val rightToLeft = LocalLayoutDirection.current == LayoutDirection.Rtl

    HideSystemBarsWhile(hidden = !barsVisible)
    PhotoViewerBackHandler(dismissState = dismissState, onBack = { currentOnBack() })
    LaunchedEffect(photoFocus) { photoFocus.requestFocus() }

    val flingVelocity = with(LocalDensity.current) { FlingVelocity.toPx() }
    // A plain Box, not BoxWithConstraints: the pager has to compose with the screen that hands it
    // its pages, or a page count and its keys could be read from two different lists.
    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { size -> dismissState.setLayout(size.height.toFloat(), flingVelocity) }
            .drawBehind { drawRect(Color.Black, alpha = dismissState.backdropAlpha) }
            .onKeyEvent { event -> handleViewerKey(event, turnBy = turnBy, onClose = { currentOnBack() }) }
    ) {
        HorizontalPager(
            state = pagerState,
            key = pageKey,
            modifier = Modifier
                .fillMaxSize()
                .onKeyEvent { event -> handlePhotoKey(event, rightToLeft = rightToLeft, turnBy = turnBy) }
                .focusRequester(photoFocus)
                .focusTarget()
        ) { page ->
            PhotoViewerPage(
                page = page,
                pagerState = pagerState,
                dismissState = dismissState,
                gestures = pageGestures,
                barsVisible = barsVisible,
                barSpace = barSpace,
                onToggleBars = { barsVisible = !barsVisible },
                content = pageContent
            )
        }
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            FadingBar(
                visible = barsVisible,
                dismissState = dismissState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .onSizeChanged { size -> if (size.height > 0) barSpace.top = size.height }
            ) {
                PhotoViewerTopBar(
                    title = title,
                    spokenTitle = rememberPageAnnouncement(pagerState, caption),
                    onBack = currentOnBack,
                    backButtonTag = backButtonTag,
                    actions = actions
                )
            }
            FadingBar(
                visible = barsVisible && caption != null,
                dismissState = dismissState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { size -> if (size.height > 0) barSpace.bottom = size.height }
            ) {
                caption?.let { PhotoCaptionBar(caption = it, onOpenUrl = onOpenUrl) }
            }
        }
    }
}

/**
 * What a screen reader says of the page showing once the pager settles on it, as the iOS app
 * words it: which photo of how many, and whose it is or when it was taken.
 *
 * It changes only once the pager has come to rest. The [caption] follows the page the pager is
 * passing, which turns halfway through a swipe, so mid-turn it would pair the photo being left
 * with the next one's credit and a polite live region would read both that and the settled line.
 */
@Composable
private fun rememberPageAnnouncement(pagerState: PagerState, caption: PhotoCaption?): String {
    val latest = pageAnnouncement(number = pagerState.settledPage + 1, count = pagerState.pageCount, caption = caption)
    val atRest by remember(pagerState) {
        derivedStateOf { !pagerState.isScrollInProgress && pagerState.currentPage == pagerState.settledPage }
    }
    val spoken = remember { mutableStateOf(latest) }
    LaunchedEffect(atRest, latest) {
        if (atRest) spoken.value = latest
    }
    return spoken.value
}

@Composable
private fun pageAnnouncement(number: Int, count: Int, caption: PhotoCaption?): String {
    val credit = caption?.spokenCredit
    return if (credit != null) {
        stringResource(R.string.photo_viewer_position_credit, number, count, credit)
    } else {
        stringResource(R.string.photo_viewer_position, number, count)
    }
}

/**
 * Follows the system back gesture with the same fade the drag down plays, and closes the viewer
 * once the gesture completes. A cancelled gesture puts the photo back.
 */
@Composable
private fun PhotoViewerBackHandler(dismissState: PhotoDismissState, onBack: () -> Unit) {
    PredictiveBackHandler { progress ->
        try {
            progress.collect { event -> dismissState.onBackProgress(event.progress) }
            onBack()
        } catch (cancelled: CancellationException) {
            dismissState.onBackCancelled()
            throw cancelled
        }
    }
}

/** A bar of the viewer: fades in and out with a tap, and away as the photo is pulled toward closing. */
@Composable
private fun FadingBar(
    visible: Boolean,
    dismissState: PhotoDismissState,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.graphicsLayer { alpha = dismissState.chromeAlpha }
    ) {
        content()
    }
}

/** An action in a [FullScreenPhotoViewer]'s top bar, drawn light over the dark photo. */
@Composable
fun PhotoViewerActionButton(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Color.White
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minWidth = ViewerTouchTarget, minHeight = ViewerTouchTarget)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = if (enabled) tint else tint.copy(alpha = DISABLED_ALPHA)
        )
    }
}

private const val DISABLED_ALPHA = 0.38f

/** Lambdas the page gestures call, made once so a recomposition never restarts a gesture. */
private class PhotoPageGestures(
    val onTap: () -> Unit,
    val onDismissReleased: (velocity: Float) -> Unit,
    val onDismissCancelled: () -> Unit
)

/**
 * A tap shows or clears the bars. A drag down let go far enough, or flicked, carries the photo
 * off with Material motion and closes the viewer; otherwise the photo springs back, as it does
 * when the system calls the drag off.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun rememberPhotoPageGestures(
    dismissState: PhotoDismissState,
    onTap: () -> Unit,
    onClose: () -> Unit
): PhotoPageGestures {
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnClose by rememberUpdatedState(onClose)
    val closeSpec by rememberUpdatedState(MaterialTheme.motionScheme.fastSpatialSpec<Float>())
    val returnSpec by rememberUpdatedState(MaterialTheme.motionScheme.defaultSpatialSpec<Float>())
    val scope = rememberCoroutineScope()
    return remember(dismissState) {
        PhotoPageGestures(
            onTap = { currentOnTap() },
            onDismissReleased = { velocity ->
                scope.launch {
                    if (dismissState.shouldDismiss(velocity)) {
                        animateDrag(dismissState, to = dismissState.pageHeight, spec = closeSpec)
                        currentOnClose()
                    } else {
                        animateDrag(dismissState, to = 0f, spec = returnSpec)
                    }
                }
            },
            onDismissCancelled = { scope.launch { animateDrag(dismissState, to = 0f, spec = returnSpec) } }
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PhotoViewerPage(
    page: Int,
    pagerState: PagerState,
    dismissState: PhotoDismissState,
    gestures: PhotoPageGestures,
    barsVisible: Boolean,
    barSpace: PhotoViewerBarSpace,
    onToggleBars: () -> Unit,
    content: @Composable PhotoPageScope.(index: Int) -> Unit
) {
    val zoomState = remember { PhotoZoomState() }
    val coroutineScope = rememberCoroutineScope()
    val zoomSpec by rememberUpdatedState(MaterialTheme.motionScheme.defaultSpatialSpec<Float>())
    // A page swiped away settles back to fitted, so it opens fitted when the hiker comes back.
    LaunchedEffect(pagerState.settledPage) {
        if (pagerState.settledPage != page) zoomState.reset()
    }
    val actions = pageAccessibilityActions(
        zoomState = zoomState,
        page = page,
        pageCount = pagerState.pageCount,
        barsVisible = barsVisible,
        onTurnTo = { target -> coroutineScope.launch { pagerState.animateScrollToPage(target) } },
        onToggleBars = onToggleBars
    )
    val pageScope = remember(zoomState, actions, barSpace) { PhotoPageScope(zoomState, actions, barSpace) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(zoomState) {
                detectTapGestures(
                    onTap = { gestures.onTap() },
                    onDoubleTap = { tap ->
                        val target = zoomState.doubleTapTarget(tap)
                        coroutineScope.launch { animateZoom(zoomState, target, zoomSpec) }
                    }
                )
            }
            .pointerInput(zoomState, dismissState) {
                awaitEachGesture { trackPageDrag(zoomState, dismissState, gestures) }
            }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = dismissState.dragOffset
                    scaleX = dismissState.photoScale
                    scaleY = dismissState.photoScale
                }
        ) {
            pageScope.content(page)
        }
    }
}

@Composable
private fun pageAccessibilityActions(
    zoomState: PhotoZoomState,
    page: Int,
    pageCount: Int,
    barsVisible: Boolean,
    onTurnTo: (Int) -> Unit,
    onToggleBars: () -> Unit
): List<CustomAccessibilityAction> {
    val zoomInLabel = stringResource(R.string.photo_viewer_zoom_in)
    val zoomOutLabel = stringResource(R.string.photo_viewer_zoom_out)
    val nextLabel = stringResource(R.string.photo_viewer_next)
    val previousLabel = stringResource(R.string.photo_viewer_previous)
    val barsLabel = stringResource(
        if (barsVisible) R.string.photo_viewer_hide_controls else R.string.photo_viewer_show_controls
    )
    // Derived, so a pinch redraws the photo without recomposing the page on every frame.
    val canZoomIn by remember(zoomState) {
        derivedStateOf { zoomState.isZoomable && zoomState.scale < zoomState.maxScale }
    }
    val canZoomOut by remember(zoomState) { derivedStateOf { zoomState.isZoomed } }
    return listOfNotNull(
        CustomAccessibilityAction(zoomInLabel) { zoomState.zoomIn() }.takeIf { canZoomIn },
        CustomAccessibilityAction(zoomOutLabel) { zoomState.zoomOut() }.takeIf { canZoomOut },
        CustomAccessibilityAction(nextLabel) {
            onTurnTo(page + 1)
            true
        }.takeIf { page + 1 < pageCount },
        CustomAccessibilityAction(previousLabel) {
            onTurnTo(page - 1)
            true
        }.takeIf { page > 0 },
        CustomAccessibilityAction(barsLabel) {
            onToggleBars()
            true
        }
    )
}

/** What a drag on a page turned out to be once it passed the touch slop. */
private enum class PageDrag { UNDECIDED, ZOOM, PAN, DISMISS, NOT_OURS }

/**
 * Follows one gesture on a page. Two fingers zoom. One finger past the touch slop pans a zoomed
 * photo that can move that way, pulls a fitted photo down toward closing, and otherwise is left
 * unconsumed for the pager, which turns the page. Consuming before the pager crosses its own slop
 * is what keeps the two from fighting.
 */
private suspend fun AwaitPointerEventScope.trackPageDrag(
    zoomState: PhotoZoomState,
    dismissState: PhotoDismissState,
    gestures: PhotoPageGestures
) {
    val tracker = PageDragTracker(zoomState, dismissState, viewConfiguration.touchSlop)
    tracker.start(awaitFirstDown(requireUnconsumed = false))
    while (tracker.follow(awaitPointerEvent())) {
        // Each event is handled in follow; the gesture ends once every finger has lifted.
    }
    if (tracker.drag != PageDrag.DISMISS) return
    if (tracker.wasCancelled) {
        gestures.onDismissCancelled()
    } else {
        gestures.onDismissReleased(tracker.releaseVelocity())
    }
}

/** What one gesture on a page has turned out to be so far, and how fast it was moving. */
private class PageDragTracker(
    private val zoomState: PhotoZoomState,
    private val dismissState: PhotoDismissState,
    private val touchSlop: Float
) {
    var drag = PageDrag.UNDECIDED
        private set

    /**
     * Whether the system called the gesture off rather than the fingers lifting, as when a dialog
     * takes the touch stream: Compose then ends it with every pointer up and already consumed.
     */
    var wasCancelled = false
        private set
    private var travel = Offset.Zero
    private val velocityTracker = VelocityTracker()

    fun start(down: PointerInputChange) {
        velocityTracker.addPosition(down.uptimeMillis, down.position)
    }

    /** Follows [event]; `false` once every finger has lifted. */
    fun follow(event: PointerEvent): Boolean {
        val pressed = event.changes.filter { it.pressed }
        if (pressed.isNotEmpty() && drag != PageDrag.NOT_OURS) {
            if (pressed.size > 1 && drag != PageDrag.DISMISS && zoomState.isZoomable) {
                pinch(event)
            } else {
                drag(pressed.first())
            }
        }
        if (pressed.isEmpty()) wasCancelled = event.changes.none { it.changedToUp() }
        return pressed.isNotEmpty()
    }

    fun releaseVelocity(): Float = velocityTracker.calculateVelocity().y

    private fun pinch(event: PointerEvent) {
        drag = PageDrag.ZOOM
        zoomState.zoomBy(event.calculateZoom(), event.calculateCentroid(useCurrent = true))
        zoomState.panBy(event.calculatePan())
        event.changes.forEach { it.consume() }
    }

    private fun drag(change: PointerInputChange) {
        velocityTracker.addPosition(change.uptimeMillis, change.position)
        val delta = change.positionChange()
        when (drag) {
            PageDrag.UNDECIDED -> decide(change, delta)
            PageDrag.ZOOM, PageDrag.PAN -> {
                zoomState.panBy(delta)
                change.consume()
            }
            PageDrag.DISMISS -> {
                dismissState.dragBy(delta.y)
                change.consume()
            }
            PageDrag.NOT_OURS -> Unit
        }
    }

    private fun decide(change: PointerInputChange, delta: Offset) {
        travel += delta
        drag = when {
            change.isConsumed -> PageDrag.NOT_OURS
            travel.getDistance() < touchSlop -> PageDrag.UNDECIDED
            zoomState.canPan(travel) -> PageDrag.PAN
            !zoomState.isZoomed && travel.y > abs(travel.x) -> PageDrag.DISMISS
            else -> PageDrag.NOT_OURS
        }
        if (drag == PageDrag.PAN || drag == PageDrag.DISMISS) change.consume()
    }
}

private suspend fun animateDrag(dismissState: PhotoDismissState, to: Float, spec: AnimationSpec<Float>) {
    animate(initialValue = dismissState.dragOffset, targetValue = to, animationSpec = spec) { value, _ ->
        dismissState.snapDrag(value)
    }
}

private suspend fun animateZoom(zoomState: PhotoZoomState, target: PhotoZoom, spec: AnimationSpec<Float>) {
    val start = zoomState.zoom
    animate(initialValue = 0f, targetValue = 1f, animationSpec = spec) { fraction, _ ->
        zoomState.snapTo(lerp(start, target, fraction))
    }
}

@Composable
private fun PhotoViewerTopBar(
    title: String,
    spokenTitle: String,
    onBack: () -> Unit,
    backButtonTag: String,
    actions: @Composable RowScope.() -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = BAR_SCRIM_ALPHA))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 4.dp, vertical = 4.dp)
    ) {
        PhotoViewerActionButton(
            iconRes = OpenHikesIcons.ArrowBack,
            contentDescription = stringResource(R.string.sheet_header_back),
            onClick = onBack,
            modifier = Modifier.testTag(backButtonTag)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp)
                // Polite, so a screen reader says which photo a turn of the page landed on.
                .semantics {
                    contentDescription = spokenTitle
                    liveRegion = LiveRegionMode.Polite
                }
        )
        actions()
    }
}

/**
 * The credit along the foot of the photo: where it comes from, and under that whose it is or which
 * hike it is from. Where the photo comes from and its license are each a link of their own, beside
 * each other while they fit and the license under the source once they do not.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhotoCaptionBar(caption: PhotoCaption, onOpenUrl: (String) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = BAR_SCRIM_ALPHA))
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
            )
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        val source = caption.sourceLink
        Column(
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .defaultMinSize(minHeight = ViewerTouchTarget)
                .then(
                    if (source != null) {
                        Modifier.clickable { onOpenUrl(source.url) }
                    } else {
                        Modifier.semantics(mergeDescendants = true) {}
                    }
                )
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .testTag(OpenHikesTestTags.PHOTO_CREDIT)
        ) {
            Text(
                text = linkedText(caption.headline, source?.words),
                style = MaterialTheme.typography.labelLarge,
                color = Color.White
            )
            caption.detail?.let { detail ->
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = DETAIL_ALPHA)
                )
            }
        }
        caption.licenseLink?.let { license ->
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = ViewerTouchTarget, minHeight = ViewerTouchTarget)
                    .clickable { onOpenUrl(license.url) }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag(OpenHikesTestTags.PHOTO_LICENSE_CREDIT)
            ) {
                Text(
                    text = linkedText(license.words, license.words),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White
                )
            }
        }
    }
}

/** [line] with [linkWords] in it underlined, as a link reads. */
private fun linkedText(line: String, linkWords: String?) = buildAnnotatedString {
    val start = linkWords?.let(line::indexOf) ?: -1
    if (linkWords == null || start < 0) {
        append(line)
    } else {
        append(line.substring(0, start))
        withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { append(linkWords) }
        append(line.substring(start + linkWords.length))
    }
}

/**
 * Hides the status and navigation bars while [hidden], as a photo viewer does when its own bars
 * are cleared away; a swipe from the edge shows them for a moment. They come back when the viewer
 * closes.
 */
@Composable
private fun HideSystemBarsWhile(hidden: Boolean) {
    val window = LocalActivity.current?.window
    val view = LocalView.current
    DisposableEffect(window, view, hidden) {
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (hidden && controller != null) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (hidden) controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}
