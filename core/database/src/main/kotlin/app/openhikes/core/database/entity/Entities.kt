package app.openhikes.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "hikes",
    indices = [
        Index(value = ["date_epoch_millis"]),
        Index(value = ["is_recording"]),
        Index(value = ["imported_from_listing_id"])
    ]
)
data class HikeEntity(
    @PrimaryKey val id: String,
    val title: String,
    @ColumnInfo(name = "custom_name") val customName: String?,
    @ColumnInfo(name = "distance_meters") val distanceMeters: Double,
    @ColumnInfo(name = "duration_seconds") val durationSeconds: Double?,
    @ColumnInfo(name = "date_epoch_millis") val dateEpochMillis: Long,
    @ColumnInfo(name = "tint_hex") val tintHex: String,
    @ColumnInfo(name = "route_width_dp") val routeWidthDp: Double,
    @ColumnInfo(name = "route_line_pattern_id") val routeLinePatternId: String,
    @ColumnInfo(name = "route_border_hex") val routeBorderHex: String,
    @ColumnInfo(name = "is_recording") val isRecording: Boolean,
    @ColumnInfo(name = "auto_follow_enabled") val autoFollowEnabled: Boolean,
    @ColumnInfo(name = "track_description") val trackDescription: String?,
    val author: String?,
    val keywords: String?,
    @ColumnInfo(name = "route_point_count") val routePointCount: Int,
    @ColumnInfo(name = "route_edit_json") val routeEditJson: String? = null,
    @ColumnInfo(name = "surface_meters_json") val surfaceMetersJson: String? = null,
    @ColumnInfo(name = "difficulty_meters_json") val difficultyMetersJson: String? = null,
    @ColumnInfo(name = "imported_from_listing_id") val importedFromListingId: String? = null,
    @ColumnInfo(name = "commons_photos_asked", defaultValue = "0") val commonsPhotosAsked: Boolean = false,
    /**
     * Points in the hike's raw trace (`hike_raw_route_chunks`), `0` when it has none, so a backup can
     * tell a missing trace from one never kept. `null` on rows written before version 10, which
     * cannot tell the two apart.
     */
    @ColumnInfo(name = "raw_route_point_count") val rawRoutePointCount: Int? = null
)

@Entity(
    tableName = "hike_original_route_chunks",
    primaryKeys = ["hike_id", "chunk_index"],
    foreignKeys = [
        ForeignKey(
            entity = HikeEntity::class,
            parentColumns = ["id"],
            childColumns = ["hike_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["hike_id"])]
)
data class HikeOriginalRouteChunkEntity(
    @ColumnInfo(name = "hike_id") val hikeId: String,
    @ColumnInfo(name = "chunk_index") val chunkIndex: Int,
    @ColumnInfo(name = "chunk_blob", typeAffinity = ColumnInfo.BLOB) val chunkBlob: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HikeOriginalRouteChunkEntity) return false
        return hikeId == other.hikeId &&
            chunkIndex == other.chunkIndex &&
            chunkBlob.contentEquals(other.chunkBlob)
    }

    override fun hashCode(): Int {
        var result = hikeId.hashCode()
        result = 31 * result + chunkIndex
        result = 31 * result + chunkBlob.contentHashCode()
        return result
    }
}

@Entity(
    tableName = "hike_raw_route_chunks",
    primaryKeys = ["hike_id", "chunk_index"],
    foreignKeys = [
        ForeignKey(
            entity = HikeEntity::class,
            parentColumns = ["id"],
            childColumns = ["hike_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["hike_id"])]
)
data class HikeRawRouteChunkEntity(
    @ColumnInfo(name = "hike_id") val hikeId: String,
    @ColumnInfo(name = "chunk_index") val chunkIndex: Int,
    @ColumnInfo(name = "chunk_blob", typeAffinity = ColumnInfo.BLOB) val chunkBlob: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HikeRawRouteChunkEntity) return false
        return hikeId == other.hikeId &&
            chunkIndex == other.chunkIndex &&
            chunkBlob.contentEquals(other.chunkBlob)
    }

    override fun hashCode(): Int {
        var result = hikeId.hashCode()
        result = 31 * result + chunkIndex
        result = 31 * result + chunkBlob.contentHashCode()
        return result
    }
}

@Entity(
    tableName = "hike_route_chunks",
    primaryKeys = ["hike_id", "chunk_index"],
    foreignKeys = [
        ForeignKey(
            entity = HikeEntity::class,
            parentColumns = ["id"],
            childColumns = ["hike_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["hike_id"])]
)
data class HikeRouteChunkEntity(
    @ColumnInfo(name = "hike_id") val hikeId: String,
    @ColumnInfo(name = "chunk_index") val chunkIndex: Int,
    @ColumnInfo(name = "chunk_blob", typeAffinity = ColumnInfo.BLOB) val chunkBlob: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HikeRouteChunkEntity) return false
        return hikeId == other.hikeId &&
            chunkIndex == other.chunkIndex &&
            chunkBlob.contentEquals(other.chunkBlob)
    }

    override fun hashCode(): Int {
        var result = hikeId.hashCode()
        result = 31 * result + chunkIndex
        result = 31 * result + chunkBlob.contentHashCode()
        return result
    }
}

@Entity(
    tableName = "trail_points",
    foreignKeys = [
        ForeignKey(
            entity = HikeEntity::class,
            parentColumns = ["id"],
            childColumns = ["hike_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["hike_id"])]
)
data class TrailPointEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "hike_id") val hikeId: String,
    val latitude: Double,
    val longitude: Double,
    @ColumnInfo(name = "elevation_meters") val elevationMeters: Double?,
    val name: String,
    val symbol: String?,
    val note: String,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
    @ColumnInfo(name = "osm_element_type") val osmElementType: String = "",
    @ColumnInfo(name = "osm_element_id") val osmElementId: Long = 0L,
    @ColumnInfo(name = "osm_facts_json") val osmFactsJson: String = "[]",
    @ColumnInfo(name = "osm_wikidata") val osmWikidata: String? = null,
    @ColumnInfo(name = "created_at_epoch_millis") val createdAtEpochMillis: Long = 0L
)

@Entity(
    tableName = "hike_walks",
    foreignKeys = [
        ForeignKey(
            entity = HikeEntity::class,
            parentColumns = ["id"],
            childColumns = ["hike_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["hike_id"]),
        Index(value = ["started_at_epoch_millis"])
    ]
)
data class HikeWalkEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "hike_id") val hikeId: String,
    @ColumnInfo(name = "started_at_epoch_millis") val startedAtEpochMillis: Long,
    @ColumnInfo(name = "ended_at_epoch_millis") val endedAtEpochMillis: Long,
    @ColumnInfo(name = "distance_meters") val distanceMeters: Double,
    @ColumnInfo(name = "duration_seconds") val durationSeconds: Double,
    @ColumnInfo(name = "covered_intervals_json") val coveredIntervalsJson: String = "[]",
    @ColumnInfo(name = "furthest_distance_meters") val furthestDistanceMeters: Double = distanceMeters,
    @ColumnInfo(name = "route_distance_meters") val routeDistanceMeters: Double = distanceMeters,
    @ColumnInfo(name = "end_reason_id") val endReasonId: String = "ended",
    @ColumnInfo(name = "route_revision") val routeRevision: String? = null
)

@Entity(
    tableName = "hike_photos",
    foreignKeys = [
        ForeignKey(
            entity = HikeEntity::class,
            parentColumns = ["id"],
            childColumns = ["hike_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["hike_id"]),
        Index(value = ["place_id"]),
        Index(value = ["hike_id", "asset_local_identifier"], unique = true)
    ]
)
data class HikePhotoEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "hike_id") val hikeId: String,
    @ColumnInfo(name = "captured_at_epoch_millis") val capturedAtEpochMillis: Long,
    @ColumnInfo(name = "path_extension") val pathExtension: String = "jpeg",
    val latitude: Double? = null,
    val longitude: Double? = null,
    @ColumnInfo(name = "asset_local_identifier") val assetLocalIdentifier: String? = null,
    @ColumnInfo(name = "match_evidence_id") val matchEvidenceId: String? = null,
    @ColumnInfo(name = "imported_from_listing_id") val importedFromListingId: String? = null,
    @ColumnInfo(name = "imported_author_name") val importedAuthorName: String? = null,
    @ColumnInfo(name = "sent_to_community_at_epoch_millis") val sentToCommunityAtEpochMillis: Long? = null,
    @ColumnInfo(name = "is_place_only") val isPlaceOnly: Boolean = false,
    @ColumnInfo(name = "place_id") val placeId: String? = null,
    @ColumnInfo(name = "license_json") val licenseJson: String? = null
)

/**
 * A Wikimedia Commons photograph a community import owes [hikeId], keyed by its stable Commons
 * id. Rows are written in the same transaction as the imported hike and removed in the same
 * transaction as the photo row that settles them, so a save interrupted or failed before its
 * photographs land can be finished later, from the saved hike, without copying any twice.
 */
@Entity(
    tableName = "hike_pending_commons_photos",
    primaryKeys = ["hike_id", "commons_id"],
    foreignKeys = [
        ForeignKey(
            entity = HikeEntity::class,
            parentColumns = ["id"],
            childColumns = ["hike_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["hike_id"])]
)
data class PendingCommonsPhotoEntity(
    @ColumnInfo(name = "hike_id") val hikeId: String,
    @ColumnInfo(name = "commons_id") val commonsId: String,
    @ColumnInfo(name = "page_id") val pageId: Int,
    val latitude: Double,
    val longitude: Double,
    @ColumnInfo(name = "captured_at_epoch_millis") val capturedAtEpochMillis: Long,
    @ColumnInfo(name = "thumbnail_url") val thumbnailUrl: String,
    @ColumnInfo(name = "credit_json") val creditJson: String,
    @ColumnInfo(name = "distance_along_route_meters") val distanceAlongRouteMeters: Double? = null
)

@Entity(tableName = "hike_local_state")
data class HikeLocalStateEntity(
    @PrimaryKey @ColumnInfo(name = "hike_id") val hikeId: String,
    @ColumnInfo(name = "list_order") val listOrder: Int?,
    @ColumnInfo(name = "climb_meters") val climbMeters: Double?,
    @ColumnInfo(name = "descent_meters") val descentMeters: Double?,
    @ColumnInfo(name = "elevation_route_revision") val elevationRouteRevision: String?,
    @ColumnInfo(name = "owns_recording_draft") val ownsRecordingDraft: Boolean,
    @ColumnInfo(name = "auto_saved_tile_keys_json") val autoSavedTileKeysJson: String,
    @ColumnInfo(name = "walk_in_progress_json") val walkInProgressJson: String? = null
)
