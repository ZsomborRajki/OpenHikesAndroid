package app.openhikes.wear.ui

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.Hyphens

/**
 * [this] style for a trail's or a hike's name, wherever the watch draws one: never hyphenated.
 *
 * A name is written in its trail's language, not the watch's, so the watch language's hyphenation
 * would split it in the wrong place (English rules give `Aussicht-spunkt`) and add a hyphen a
 * reader could take for part of a name that has hyphens of its own (`Hans-Ertl-Weg`). A word wider
 * than the line breaks where the line runs out, with nothing added, as the phone's place rows do.
 * The text is always the whole name, however it wraps, so TalkBack reads it whole.
 *
 * Compose leaves text unhyphenated unless its style asks otherwise; a name says so outright, so no
 * later theme or typography brings hyphens back to it. The tile draws a name through ProtoLayout,
 * which asks for no hyphenation, and only where every word of its line fits whole
 * (`TileDetailLine`).
 */
internal fun TextStyle.forTrailName(): TextStyle = copy(hyphens = Hyphens.None)
