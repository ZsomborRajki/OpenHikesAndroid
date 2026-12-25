package app.openhikes.shell

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.ExpandedFullScreenSearchBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarState
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.designsystem.theme.mapControlSurface
import app.openhikes.core.designsystem.theme.mapSheetSurface
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.launch

private val SearchBarTopMargin = 8.dp
private val SearchBarHorizontalMargin = 12.dp
private val SearchBarShadowElevation = 5.dp
private val SearchBarTouchTarget = 48.dp
private const val SEARCH_HINT_ALPHA = 0.7f

/**
 * Vertical space the top search bar takes below the status bar at default font scale, its top
 * margin included. Only a first-frame estimate: the bar reports its measured extent through
 * `onExtentChanged`, because it grows with the hiker's font scale.
 */
internal val MapTopSearchBarDefaultExtent = SearchBarTopMargin + SearchBarTouchTarget

/**
 * Stateful pieces the top search bar needs from the app: what happens when it opens or closes,
 * what the IME search action does, and the results to list. Supplied from outside so the shell
 * stays previewable without Hilt; the default lists nothing.
 *
 * [onExpandedChange] runs before the shell is told, so [ShellHomeScope.isSearchActiveState] still
 * says whether the search that opens here was open already, in the side panel or before the
 * activity was recreated.
 */
@Immutable
data class ShellTopSearchContent(
    val onExpandedChange: (expanded: Boolean, scope: ShellHomeScope) -> Unit = { _, _ -> },
    val onSubmit: (ShellHomeScope) -> Unit = {},
    val onClear: (ShellHomeScope) -> Unit = { scope -> scope.onClearSearch() },
    val results: @Composable ColumnScope.(ShellHomeScope) -> Unit = {}
)

/**
 * Search pill floating over the top of the map on compact windows, opening the Material 3
 * full-screen search when tapped — where hikers coming from Google Maps look for search.
 *
 * The collapsed pill also carries Settings, since the app has no account avatar to put there.
 *
 * [currentQuery] must return the shell's query synchronously. [ShellHomeScope.searchQueryState]
 * can lag a frame behind the ViewModel, and comparing the field against a lagging value would
 * overwrite characters typed in the meantime.
 *
 * [onExtentChanged] reports the height the pill takes below the status bar, top margin included,
 * so map chrome and the expanded sheet can start beneath it at any font scale.
 *
 * A search the hiker had open in the side panel's docked field reopens here, full screen, when the
 * window narrows to the compact layout. [isCoveredByRoute] tells the bar, as it leaves, whether a
 * route now covers the home screen, which ends the search. Any other exit (the window widening
 * into the side panel, the activity being recreated) leaves the search open for whichever field
 * shows next.
 */
@Composable
internal fun MapTopSearchBar(
    scope: ShellHomeScope,
    isSearchActive: Boolean,
    currentQuery: () -> String,
    content: ShellTopSearchContent,
    modifier: Modifier = Modifier,
    isCoveredByRoute: () -> Boolean = { true },
    onExtentChanged: (Dp) -> Unit = {}
) {
    val density = LocalDensity.current
    val opensExpanded = remember { isSearchActive && currentQuery().isNotBlank() }
    val searchBarState = rememberSearchBarState(
        initialValue = if (opensExpanded) SearchBarValue.Expanded else SearchBarValue.Collapsed
    )
    val textFieldState = rememberTextFieldState(initialText = currentQuery())
    val coroutineScope = rememberCoroutineScope()
    val session = remember { TopSearchSession() }
    val collapse: () -> Unit = { coroutineScope.launch { searchBarState.animateToCollapsed() } }
    // Remembered, so the bar opening or closing does not rebuild every callback the fields and
    // the results hold.
    val expandedScope = remember(scope, collapse) {
        scope.collapsingOnNavigation {
            session.keepsQueryOnClose = true
            collapse()
        }
    }
    val fields = TopSearchFields(
        textFieldState = textFieldState,
        searchBarState = searchBarState,
        hasQuery = remember(textFieldState) {
            derivedStateOf(structuralEqualityPolicy()) { textFieldState.text.isNotEmpty() }
        },
        queryPush = remember(scope.onSearchQueryChange) { QueryPushTransformation(scope.onSearchQueryChange) },
        onSubmit = { content.onSubmit(expandedScope) },
        onClear = { content.onClear(scope) }
    )

    SyncShellQueryIntoField(textFieldState, scope, currentQuery)
    ReportTopSearchExpansion(searchBarState, session, scope, content, isCoveredByRoute)
    // The shell can leave search on its own (system Back at the activity, a deep link). Follow it
    // so the full-screen search never stays open over a shell that has already moved on.
    LaunchedEffect(isSearchActive) {
        if (!isSearchActive && searchBarState.currentValue == SearchBarValue.Expanded) {
            session.keepsQueryOnClose = true
            searchBarState.animateToCollapsed()
        }
    }

    SearchBar(
        state = searchBarState,
        inputField = {
            CollapsedSearchField(fields = fields, onOpenSettings = scope.onOpenSettings)
        },
        colors = SearchBarDefaults.colors(containerColor = MaterialTheme.colorScheme.mapControlSurface),
        shadowElevation = SearchBarShadowElevation,
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            )
            .onSizeChanged { size -> onExtentChanged(with(density) { size.height.toDp() }) }
            .padding(start = SearchBarHorizontalMargin, top = SearchBarTopMargin, end = SearchBarHorizontalMargin)
    )
    // The full-screen search is a window of its own, and Material picks its status and navigation bar
    // icons from the content color around this call. Nothing over the bare map sets one, and the
    // default is black: dark icons on the dark search.
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        ExpandedFullScreenSearchBar(
            state = searchBarState,
            colors = SearchBarDefaults.colors(containerColor = MaterialTheme.colorScheme.mapSheetSurface),
            inputField = { ExpandedSearchField(fields = fields, onCollapse = collapse) }
        ) {
            content.results(this, expandedScope)
        }
    }
}

/**
 * Everything both input fields share. The collapsed pill and the expanded full-screen field are
 * two text fields over one [TextFieldState], as the Material search bar requires.
 *
 * [hasQuery] changes only when the field empties or stops being empty. Each Clear button reads it
 * in its trailing slot, and only the expanded field reads it when search is open.
 */
@Immutable
private data class TopSearchFields(
    val textFieldState: TextFieldState,
    val searchBarState: SearchBarState,
    val hasQuery: State<Boolean>,
    val queryPush: InputTransformation,
    val onSubmit: () -> Unit,
    val onClear: () -> Unit
)

/**
 * Pushes every edit the hiker makes to the shell in the same call that changes the field, so the
 * shell's query and the field can only differ when the shell changed it (a clear, or a selected
 * place's name).
 */
private class QueryPushTransformation(private val onQueryChange: (String) -> Unit) : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        onQueryChange(asCharSequence().toString())
    }
}

@Composable
private fun SyncShellQueryIntoField(textFieldState: TextFieldState, scope: ShellHomeScope, currentQuery: () -> String) {
    val latestCurrentQuery by rememberUpdatedState(currentQuery)
    LaunchedEffect(textFieldState, scope.searchQueryState) {
        snapshotFlow { scope.searchQueryState.value }.collect {
            val query = latestCurrentQuery()
            if (query != textFieldState.text.toString()) {
                textFieldState.setTextAndPlaceCursorAtEnd(query)
            }
        }
    }
}

/**
 * Whether closing the full-screen search should keep the query. Choosing a place, a hike, or a
 * trail keeps what that choice left in the pill; backing out without choosing discards the
 * abandoned search, the way Google Maps does.
 */
private class TopSearchSession {
    var keepsQueryOnClose = false
}

/**
 * Tells the shell and the app when the full-screen search opens and closes, and clears an
 * abandoned query.
 *
 * The query is cleared when the close *starts*, while the bar still counts as expanded. Material's
 * input field re-opens a collapsed, focused search bar whenever its text grows, so the query must
 * never change behind a bar that has already collapsed but not yet given up focus.
 *
 * Leaving composition ends the search only when a route has opened over the home screen.
 */
@Composable
private fun ReportTopSearchExpansion(
    searchBarState: SearchBarState,
    session: TopSearchSession,
    scope: ShellHomeScope,
    content: ShellTopSearchContent,
    isCoveredByRoute: () -> Boolean
) {
    val latestScope by rememberUpdatedState(scope)
    val latestContent by rememberUpdatedState(content)
    val isExpanded = searchBarState.currentValue == SearchBarValue.Expanded
    val isClosing = isExpanded && searchBarState.targetValue == SearchBarValue.Collapsed
    LaunchedEffect(isExpanded) {
        if (isExpanded) session.keepsQueryOnClose = false
        latestContent.onExpandedChange(isExpanded, latestScope)
        latestScope.onTopSearchExpandedChange(isExpanded)
    }
    LaunchedEffect(isClosing) {
        if (isClosing && !session.keepsQueryOnClose) latestContent.onClear(latestScope)
    }
    val latestIsCoveredByRoute by rememberUpdatedState(isCoveredByRoute)
    DisposableEffect(Unit) {
        onDispose {
            if (latestIsCoveredByRoute()) latestScope.onTopSearchExpandedChange(false)
        }
    }
}

/**
 * Closes the full-screen search before any result takes the hiker somewhere else, so the
 * destination (a hike, a preview, or a place) is what they see next.
 */
private fun ShellHomeScope.collapsingOnNavigation(collapse: () -> Unit): ShellHomeScope = copy(
    onOpenHike = { hikeId ->
        collapse()
        onOpenHike(hikeId)
    },
    onOpenPlace = { place ->
        collapse()
        onOpenPlace(place)
    },
    onOpenCommunityPreview = { listingId ->
        collapse()
        onOpenCommunityPreview(listingId)
    },
    onOpenRecording = {
        collapse()
        onOpenRecording()
    }
)

@Composable
private fun CollapsedSearchField(fields: TopSearchFields, onOpenSettings: () -> Unit) {
    val isExpanded = fields.searchBarState.currentValue == SearchBarValue.Expanded
    SearchBarDefaults.InputField(
        textFieldState = fields.textFieldState,
        searchBarState = fields.searchBarState,
        onSearch = { fields.onSubmit() },
        // While the full-screen search is open its own field answers to these tags.
        modifier = (if (isExpanded) Modifier else Modifier.testTag(OpenHikesTestTags.MAP_SEARCH))
            .compactSearchField(),
        textStyle = pillTextStyle(),
        placeholder = { SearchPlaceholder(style = pillTextStyle()) },
        colors = SearchBarDefaults.inputFieldColors(
            unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = SEARCH_HINT_ALPHA)
        ),
        leadingIcon = { Icon(painter = painterResource(OpenHikesIcons.Search), contentDescription = null) },
        trailingIcon = {
            HomeSearchActions(
                showClear = !isExpanded && fields.hasQuery.value,
                onClear = fields.onClear,
                onOpenSettings = onOpenSettings
            )
        },
        inputTransformation = fields.queryPush,
        keyboardOptions = SearchKeyboardOptions
    )
}

@Composable
private fun pillTextStyle(): TextStyle = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, lineHeight = 24.sp)

/**
 * The Material field reserves 16dp above and below the text. Constraining it to 48dp would
 * squeeze the text into 16dp. Let it measure its full line, then trim just the spare padding
 * inside the pill, preserving both the 48dp targets and any growth at larger font scales. The
 * full-screen field gets the pill's exact height from Material, so it needs the same space back.
 */
internal fun Modifier.compactSearchField(): Modifier = heightIn(min = SearchBarTouchTarget)
    .layout { measurable, constraints ->
        val trim = (SearchBarDefaults.InputFieldHeight - SearchBarTouchTarget).roundToPx()
        val field = measurable.measure(constraints.offset(vertical = trim))
        layout(field.width, field.height - trim) {
            field.placeRelative(0, -trim / 2)
        }
    }

@Composable
private fun ExpandedSearchField(fields: TopSearchFields, onCollapse: () -> Unit) {
    SearchBarDefaults.InputField(
        textFieldState = fields.textFieldState,
        searchBarState = fields.searchBarState,
        onSearch = { fields.onSubmit() },
        modifier = Modifier.testTag(OpenHikesTestTags.MAP_SEARCH).compactSearchField(),
        placeholder = { SearchPlaceholder() },
        leadingIcon = {
            IconButton(
                onClick = onCollapse,
                modifier = Modifier
                    .defaultMinSize(minWidth = SearchBarTouchTarget, minHeight = SearchBarTouchTarget)
                    .testTag(OpenHikesTestTags.MAP_SEARCH_BACK)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.ArrowBack),
                    contentDescription = stringResource(R.string.home_search_close_description)
                )
            }
        },
        trailingIcon = {
            if (fields.hasQuery.value) {
                ClearSearchButton(onClear = fields.onClear)
            }
        },
        inputTransformation = fields.queryPush,
        keyboardOptions = SearchKeyboardOptions
    )
}

@Composable
internal fun SearchPlaceholder(style: TextStyle = LocalTextStyle.current) {
    Text(
        text = stringResource(R.string.home_search_placeholder),
        style = style,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun HomeSearchActions(showClear: Boolean, onClear: () -> Unit, onOpenSettings: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (showClear) ClearSearchButton(onClear = onClear)
        IconButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .defaultMinSize(minWidth = SearchBarTouchTarget, minHeight = SearchBarTouchTarget)
                .testTag(OpenHikesTestTags.SETTINGS_BUTTON)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Settings),
                contentDescription = stringResource(R.string.home_settings_description)
            )
        }
    }
}

@Composable
private fun ClearSearchButton(onClear: () -> Unit) {
    IconButton(
        onClick = onClear,
        modifier = Modifier
            .defaultMinSize(minWidth = SearchBarTouchTarget, minHeight = SearchBarTouchTarget)
            .testTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Close),
            contentDescription = stringResource(R.string.home_search_clear_description)
        )
    }
}

private val SearchKeyboardOptions = KeyboardOptions(
    capitalization = KeyboardCapitalization.Words,
    autoCorrectEnabled = false
)
