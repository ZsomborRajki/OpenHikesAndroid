package app.openhikes.core.ui.components

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * How many pixels taller the room a screen is laid out in becomes once its container rests at its
 * tallest: on a phone, the sheet expanded. The room the screen measures now, plus this, is the room
 * it has at rest, whatever detent the sheet is at or passing through.
 *
 * Call it while measuring only, never in composition: the sheet moves every frame of a drag, and a
 * call in a measure block re-measures without recomposing anything. It is zero wherever the room
 * does not move: the side panel, a full window, previews and tests.
 *
 * A screen whose arrangement depends on its height (the paywall pins its offer or leads with it)
 * decides against the room at rest, so the sheet's own motion never rearranges it.
 *
 * A composition local, the app's only one, because the screens are Navigation 3 entries the shell
 * hosts through feature-installed entry providers, which take nothing from the container they are
 * shown in; threading it through every installer would hand all screens a value one of them uses.
 * Its default is right everywhere outside the sheet.
 */
@Suppress("ComposeCompositionLocalUsage")
val LocalRoomToExpand = staticCompositionLocalOf<() -> Int> { NoRoomToExpand }

/** No room to expand: the screen's room is already the room it has at rest. */
val NoRoomToExpand: () -> Int = { 0 }
