package app.openhikes.core.ui.components

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Whether the sheet around a screen can be lowered until its edge cuts through what the screen shows. The
 * screen then leaves out what is not whole, half a button or half a line, until the sheet is raised far
 * enough. What is left out is not placed, so that TalkBack and a keyboard do not find it either.
 *
 * Only the map's bottom sheet sets it, at every text size: long words on a narrow phone need as much room as
 * large text does. Each screen asks whether the part fits, and changes nothing where it does. A side panel
 * cannot be raised, so nothing may be left out of one.
 *
 * Ambient, and not a parameter of every screen: it is a fact about the window's layout, and the screens
 * are the same in the sheet and in the panel.
 */
@Suppress("ComposeCompositionLocalUsage")
val LocalSheetHidesCutRows = staticCompositionLocalOf { false }
