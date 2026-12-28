package app.openhikes.core.map

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.MAP_METERS_PER_DEGREE
import app.openhikes.core.model.PhotoMapPin
import app.openhikes.core.model.RouteTint
import app.openhikes.core.ui.components.PhotoPresentationFormatter
import app.openhikes.core.ui.format.PhotoPinWords
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.InteractionHaptics
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.cos
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Single rendered photo marker on the live map, grouping one or more photos sharing an exact
 * coordinate in gallery order.
 */
@Immutable
data class MapPhotoPinItem(
    val pin: PhotoMapPin,
    val tintHex: String,
    val spokenLabel: String,
    val subtitle: String? = null,
    val previewAccessibilityLabel: String = spokenLabel
) {
    val id: String
        get() = pin.id

    val coordinate: GeoCoordinate
        get() = pin.coordinate

    val count: Int
        get() = pin.count

    fun contains(photoId: String): Boolean = pin.contains(photoId)
}

/**
 * Map photo pins and open callout selection published by the deepest photo-aware route.
 */
@Immutable
data class MapTrailPhotosOverlay(
    val pins: List<MapPhotoPinItem> = emptyList(),
    val selectedPinId: String? = null,
    val selectionToken: Long = 0L
) {
    val hasVisibleContent: Boolean
        get() = pins.isNotEmpty()

    val selectedPin: MapPhotoPinItem?
        get() = selectedPinId?.let { id -> pins.firstOrNull { it.id == id } }
}

/**
 * Callbacks delivering photo pin taps, callout preview taps, and off-main thumbnail loads back to
 * the owning feature ViewModel.
 */
interface TrailPhotosMapInteractionHandler {
    fun onTapPhotoPin(pinId: String) = Unit

    fun onTapPhotoCallout(photoId: String) = Unit

    suspend fun loadThumbnailBytes(photo: HikePhoto): ByteArray? = null
}

/**
 * Per-route registration stored inside [TrailPhotosOverlayState].
 */
data class TrailPhotosClaim(
    val routeKey: Any,
    val overlay: MapTrailPhotosOverlay,
    val handler: TrailPhotosMapInteractionHandler? = null
)

/**
 * Isolated state holder keyed by Nav3 `routeKey` so photo pins and callout selections always
 * belong to the deepest active map owner (hike detail, place detail, community trail preview, or
 * active recording) and withdraw immediately on returning to the library list. A full-screen photo
 * covers the map and publishes no pins of its own; see [openPhotoPin].
 *
 * An open callout covers part of the map, so it closes the same two ways on every one of those
 * screens: a second tap on its pin ([togglePin]) and a tap anywhere else on the map
 * ([closeCallout]), which the shell spends on that alone. A screen reader taps the pin too, or uses
 * the map's own action for it: it is not offered a pin that the sheet or a control cuts off.
 */
@Singleton
class TrailPhotosOverlayState @Inject constructor() {
    private val lock = Any()
    private val tokenGenerator = AtomicLong(0L)
    private val haptics = InteractionHaptics()
    val pinHaptics = haptics.changes
    private val claimsByRoute = LinkedHashMap<Any, TrailPhotosClaim>()
    private val claimsFlow = MutableStateFlow<Map<Any, TrailPhotosClaim>>(emptyMap())

    val claims: StateFlow<Map<Any, TrailPhotosClaim>> = claimsFlow.asStateFlow()

    fun setClaim(claim: TrailPhotosClaim) {
        synchronized(lock) {
            publishClaim(claim)
        }
    }

    /** Publishes the photos belonging to this screen, even if none of them has a coordinate yet. */
    fun setHikePhotos(
        routeKey: Any,
        photos: List<HikePhoto>,
        tintHex: String,
        words: PhotoPinWords,
        is24Hour: Boolean?,
        handler: TrailPhotosMapInteractionHandler
    ) {
        if (photos.isEmpty()) {
            clearClaim(routeKey)
            return
        }
        val tint = tintHex.ifBlank { RouteTint.DEFAULT_HEX }
        val pins = PhotoMapPin.pinsFor(photos).map { pin ->
            MapPhotoPinItem(
                pin = pin,
                tintHex = tint,
                spokenLabel = PhotoPresentationFormatter.pinSpokenLabel(pin, words, is24Hour = is24Hour),
                subtitle = PhotoPresentationFormatter.pinSubtitle(pin, words),
                previewAccessibilityLabel = PhotoPresentationFormatter.pinPreviewLabel(pin, words, is24Hour = is24Hour)
            )
        }
        setPins(routeKey, pins, handler)
    }

    /** Keeps an open callout if its photo is still present, even when the group's ID changes. */
    fun setPins(routeKey: Any, pins: List<MapPhotoPinItem>, handler: TrailPhotosMapInteractionHandler) {
        synchronized(lock) {
            val previous = claimsByRoute[routeKey]?.overlay
            val selected = previous?.selectedPinId?.let { id -> pins.firstOrNull { it.contains(id) } }
            val overlay = MapTrailPhotosOverlay(
                pins = pins,
                selectedPinId = selected?.id,
                selectionToken = previous?.selectionToken ?: 0L
            )
            publishClaim(TrailPhotosClaim(routeKey, overlay, handler))
        }
    }

    private fun publishClaim(claim: TrailPhotosClaim) {
        claimsByRoute[claim.routeKey] = claim
        claimsFlow.value = HashMap(claimsByRoute)
    }

    fun clearClaim(routeKey: Any) {
        synchronized(lock) {
            if (claimsByRoute.remove(routeKey) != null) {
                claimsFlow.value = HashMap(claimsByRoute)
            }
        }
    }

    fun claimFor(routeKey: Any?): TrailPhotosClaim? = if (routeKey == null) {
        null
    } else {
        synchronized(lock) { claimsByRoute[routeKey] }
    }

    /** A tap on the pin holding [photoId] on the map of [routeKey]: opens its callout, or closes it if it is open. */
    fun togglePin(routeKey: Any, photoId: String) {
        synchronized(lock) {
            val current = claimsByRoute[routeKey] ?: return
            val tapped = current.overlay.pins.firstOrNull { it.contains(photoId) }
            val opening = tapped?.id?.takeIf { it != current.overlay.selectedPinId }
            selectPin(current, opening)
            if (opening != null) haptics.signal(InteractionHaptic.TARGET_HIT)
        }
    }

    /**
     * Closes the callout open on the map of [routeKey] and returns whether there was one. Read from the
     * claim itself, not from what the map drew last, so a callout just closed never takes a second tap.
     */
    fun closeCallout(routeKey: Any?): Boolean = synchronized(lock) {
        val open = routeKey?.let { claimsByRoute[it] }?.takeIf { it.overlay.selectedPin != null }
        if (open != null) selectPin(open, pinId = null)
        open != null
    }

    private fun selectPin(claim: TrailPhotosClaim, pinId: String?, pins: List<MapPhotoPinItem> = claim.overlay.pins) {
        val overlay = claim.overlay.copy(
            pins = pins,
            selectedPinId = pinId,
            selectionToken = tokenGenerator.incrementAndGet()
        )
        publishClaim(claim.copy(overlay = overlay))
    }

    /**
     * Opens the pin of [photoId] on the map of [routeKey], the screen a full-screen photo closes onto
     * when the hiker asks where it was taken. Returns whether a pin opened.
     *
     * If a place leaves that photo out, borrow the gallery's complete [pin] until the place next
     * publishes its pins. Replace the group at that coordinate in place, keeping the gallery's order
     * and labels together. The first photo (the pin ID) can differ between the two groups.
     */
    fun openPhotoPin(routeKey: Any, photoId: String, pin: MapPhotoPinItem?): Boolean = synchronized(lock) {
        val current = claimsByRoute[routeKey] ?: return@synchronized false
        val pins = current.overlay.pins
        val existing = pins.firstOrNull { it.contains(photoId) }
        if (existing != null) {
            selectPin(current, existing.id)
        } else {
            val borrowed = pin?.takeIf { it.contains(photoId) } ?: return@synchronized false
            val index = pins.indexOfFirst { it.coordinate == borrowed.coordinate }
            val updated = if (index < 0) pins + borrowed else pins.toMutableList().apply { set(index, borrowed) }
            selectPin(current, borrowed.id, updated)
        }
        true
    }

    companion object {
        private const val PHOTO_SPOT_HALF_SPAN_METERS = 250.0
        private const val MIN_COS_LAT = 0.05
        private const val MAX_LAT = 85.0
        private const val MIN_LON = -180.0
        private const val MAX_LON = 180.0
        private const val RAD_PER_DEG = PI / 180.0

        /**
         * Builds a ~500 m × 500 m bounding box centered on [coordinate] matching iOS's
         * `MapController.showPhotoSpot` camera framing.
         */
        fun photoSpotBounds(coordinate: GeoCoordinate): GeoBoundingBox {
            val latDelta = PHOTO_SPOT_HALF_SPAN_METERS / MAP_METERS_PER_DEGREE
            val cosLat = cos(coordinate.latitude * RAD_PER_DEG).coerceAtLeast(MIN_COS_LAT)
            val lonDelta = PHOTO_SPOT_HALF_SPAN_METERS / (MAP_METERS_PER_DEGREE * cosLat)
            val south = (coordinate.latitude - latDelta).coerceIn(-MAX_LAT, MAX_LAT)
            val north = (coordinate.latitude + latDelta).coerceIn(south, MAX_LAT)
            val west = (coordinate.longitude - lonDelta).coerceIn(MIN_LON, MAX_LON)
            val east = (coordinate.longitude + lonDelta).coerceIn(west, MAX_LON)
            return GeoBoundingBox(
                southLat = south,
                westLon = west,
                northLat = north,
                eastLon = east
            )
        }
    }
}
