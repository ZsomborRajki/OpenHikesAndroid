package app.openhikes.wear.ui

import androidx.compose.ui.graphics.ImageBitmap
import app.openhikes.core.model.TileAddress

/** Where a trail's map gets its pictures: those [held], each read with [load]. */
internal class TrailMapPictures(val held: () -> Set<TileAddress>, val load: suspend (TileAddress) -> ImageBitmap?)
