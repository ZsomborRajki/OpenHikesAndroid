package app.openhikes.core.ui.components

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Whether the sheet around a screen can be lowered over large text, which then needs more room than
 * the lowered sheet has. A screen leaves out there what its edge would cut through, half a button or
 * half a line, until the sheet is raised far enough to show it whole. What is left out is not placed,
 * so that TalkBack and a keyboard do not find it either.
 *
 * Only the map's bottom sheet sets it, and only for text larger than normal: what a screen puts on a
 * lowered sheet is made to fit at the normal size. A side panel cannot be raised, so nothing may be
 * left out of one.
 *
 * Ambient, and not a parameter of every screen: it is a fact about the window's layout, and the screens
 * are the same in the sheet and in the panel.
 */
@Suppress("ComposeCompositionLocalUsage")
val LocalSheetHidesCutRows = staticCompositionLocalOf { false }
