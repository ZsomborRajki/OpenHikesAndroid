package app.openhikes.core.model

import java.util.concurrent.atomic.AtomicLong

/**
 * An immutable contiguous slice of a live recording trace together with its pre-split walked and
 * paused coordinate segments.
 *
 * When [anchor] is non-null, it is the last point of the immediately preceding chunk; the leg from
 * [anchor] to the first point of [points] belongs to this chunk (walked unless that first point
 * carries [RouteBoundary.PAUSED], in which case it is a paused stretch). That guarantees every leg
 * in the full trace belongs to exactly one chunk with no gaps or duplicates at chunk boundaries.
 */
class RecordingTraceChunk internal constructor(
    val id: Long,
    val points: List<RouteCoordinate>,
    val walkedSegments: List<List<GeoCoordinate>>,
    val pausedSegments: List<List<GeoCoordinate>>,
    val anchor: RouteCoordinate? = null
) {
    val lastPoint: RouteCoordinate?
        get() = points.lastOrNull()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RecordingTraceChunk) return false
        return id == other.id &&
            anchor == other.anchor &&
            points == other.points
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + (anchor?.hashCode() ?: 0)
        result = 31 * result + points.hashCode()
        return result
    }

    companion object {
        val Empty: RecordingTraceChunk = RecordingTraceChunk(
            id = 0L,
            points = emptyList(),
            walkedSegments = emptyList(),
            pausedSegments = emptyList(),
            anchor = null
        )

        /**
         * Builds an immutable [RecordingTraceChunk] from [points] and optional preceding [anchor],
         * precomputing its walked and paused coordinate segments once.
         */
        fun from(id: Long, points: List<RouteCoordinate>, anchor: RouteCoordinate? = null): RecordingTraceChunk {
            if (points.isEmpty()) {
                return RecordingTraceChunk(
                    id = id,
                    points = emptyList(),
                    walkedSegments = emptyList(),
                    pausedSegments = emptyList(),
                    anchor = anchor
                )
            }
            val offset = if (anchor != null) 1 else 0
            val combinedSize = points.size + offset
            val pauseIndices = ArrayList<Int>()
            for (i in points.indices) {
                val combinedIndex = i + offset
                if (combinedIndex >= 1 && points[i].isPauseBoundary) {
                    pauseIndices.add(combinedIndex)
                }
            }
            val runs = TrailRuns(pointCount = combinedSize, pauseIndices = pauseIndices)
            val walked = runs.walkedRuns.map { range ->
                buildCoordinateSegment(range, anchor, points, offset)
            }
            val paused = runs.pausedStretches.map { range ->
                buildCoordinateSegment(range, anchor, points, offset)
            }
            return RecordingTraceChunk(
                id = id,
                points = points,
                walkedSegments = walked,
                pausedSegments = paused,
                anchor = anchor
            )
        }

        private fun buildCoordinateSegment(
            range: IntRange,
            anchor: RouteCoordinate?,
            points: List<RouteCoordinate>,
            offset: Int
        ): List<GeoCoordinate> {
            val result = ArrayList<GeoCoordinate>(range.last - range.first + 1)
            for (combinedIndex in range) {
                val coord = if (offset == 1 && combinedIndex == 0) {
                    requireNotNull(anchor).coordinate
                } else {
                    points[combinedIndex - offset].coordinate
                }
                result.add(coord)
            }
            return result
        }
    }
}

/**
 * Incrementally builds immutable [RecordingTraceSnapshot]s by sealing completed prefixes into
 * fixed-size [RecordingTraceChunk]s and rebuilding only the short active tail on appends or
 * live trail-matching revisions.
 *
 * Keeping at least one committed point unsealed whenever committed points exist guarantees that
 * [appendCommittedJoining] and provisional tail joins (which may inspect or replace the final
 * committed fix on a resumed boundary) never mutate an already-sealed chunk or earlier snapshot.
 */
class RecordingTraceBuilder(private val chunkSize: Int = DEFAULT_CHUNK_SIZE) {
    init {
        require(chunkSize >= 1) { "chunkSize must be at least 1, got $chunkSize" }
    }

    private val sealedChunks = ArrayList<RecordingTraceChunk>()
    private var sealedChunksSnapshot: List<RecordingTraceChunk> = emptyList()
    private var sealedPointCount: Int = 0
    private val openCommitted = ArrayList<RouteCoordinate>()
    private val provisional = ArrayList<RouteCoordinate>()

    private var sealedRevision: Long = nextRevisionId()
    private var revision: Long = sealedRevision
    private var dirty: Boolean = true
    private var cachedSnapshot: RecordingTraceSnapshot? = null

    fun reset() {
        sealedChunks.clear()
        sealedChunksSnapshot = emptyList()
        sealedPointCount = 0
        openCommitted.clear()
        provisional.clear()
        sealedRevision = nextRevisionId()
        dirty = true
        cachedSnapshot = null
    }

    fun appendCommitted(point: RouteCoordinate) {
        openCommitted.add(point)
        sealOverflow()
        dirty = true
    }

    fun appendCommittedJoining(segment: List<RouteCoordinate>) {
        if (segment.isEmpty()) return
        openCommitted.appendJoiningRoute(segment)
        sealOverflow()
        dirty = true
    }

    fun appendProvisional(point: RouteCoordinate) {
        provisional.add(point)
        dirty = true
    }

    fun setProvisional(points: List<RouteCoordinate>) {
        provisional.clear()
        provisional.addAll(points)
        dirty = true
    }

    fun rebuild(committed: List<RouteCoordinate>, provisional: List<RouteCoordinate> = emptyList()) {
        reset()
        var index = 0
        while (committed.size - index > chunkSize) {
            val chunkPoints = committed.subList(index, index + chunkSize).toList()
            val anchor = sealedChunks.lastOrNull()?.lastPoint
            sealedChunks.add(
                RecordingTraceChunk.from(
                    id = nextChunkId(),
                    points = chunkPoints,
                    anchor = anchor
                )
            )
            sealedPointCount += chunkPoints.size
            index += chunkSize
        }
        for (i in index until committed.size) {
            openCommitted.add(committed[i])
        }
        if (sealedChunks.isNotEmpty()) {
            sealedChunksSnapshot = sealedChunks.toList()
        }
        this.provisional.addAll(provisional)
        dirty = true
    }

    fun snapshot(hikeId: HikeId?, tintHex: String = RouteTint.DEFAULT_HEX): RecordingTraceSnapshot {
        val cached = cachedSnapshot
        val result = if (!dirty && cached != null) {
            if (cached.hikeId == hikeId && cached.tintHex == tintHex) {
                cached
            } else {
                RecordingTraceSnapshot.chunked(
                    hikeId = hikeId,
                    tintHex = tintHex,
                    sealedChunks = cached.sealedChunks,
                    tail = cached.tail,
                    pointCount = cached.pointCount,
                    sealedRevision = cached.sealedRevision,
                    revision = cached.revision
                ).also { cachedSnapshot = it }
            }
        } else {
            if (dirty) {
                revision = nextRevisionId()
                dirty = false
            }
            val tailPoints = buildTailPoints()
            val anchor = sealedChunksSnapshot.lastOrNull()?.lastPoint
            val tailChunk = if (tailPoints.isEmpty()) {
                RecordingTraceChunk.Empty
            } else {
                RecordingTraceChunk.from(
                    id = nextChunkId(),
                    points = tailPoints,
                    anchor = anchor
                )
            }
            RecordingTraceSnapshot.chunked(
                hikeId = hikeId,
                tintHex = tintHex,
                sealedChunks = sealedChunksSnapshot,
                tail = tailChunk,
                pointCount = sealedPointCount + tailChunk.points.size,
                sealedRevision = sealedRevision,
                revision = revision
            ).also { cachedSnapshot = it }
        }
        return result
    }

    private fun sealOverflow() {
        if (openCommitted.size <= chunkSize) return
        while (openCommitted.size > chunkSize) {
            val chunkPoints = ArrayList<RouteCoordinate>(chunkSize)
            for (i in 0 until chunkSize) {
                chunkPoints.add(openCommitted[i])
            }
            openCommitted.subList(0, chunkSize).clear()
            val anchor = sealedChunks.lastOrNull()?.lastPoint
            sealedChunks.add(
                RecordingTraceChunk.from(
                    id = nextChunkId(),
                    points = chunkPoints,
                    anchor = anchor
                )
            )
            sealedPointCount += chunkPoints.size
        }
        sealedChunksSnapshot = sealedChunks.toList()
        sealedRevision = nextRevisionId()
    }

    private fun buildTailPoints(): List<RouteCoordinate> = when {
        openCommitted.isEmpty() && provisional.isEmpty() -> emptyList()
        provisional.isEmpty() -> openCommitted.toList()
        openCommitted.isEmpty() -> provisional.toList()
        else -> ArrayList<RouteCoordinate>(openCommitted.size + provisional.size).apply {
            addAll(openCommitted)
            appendJoiningRoute(provisional)
        }
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE: Int = 128

        private val chunkIdCounter = AtomicLong(1L)
        private val revisionCounter = AtomicLong(1L)

        internal fun nextChunkId(): Long = chunkIdCounter.getAndIncrement()

        internal fun nextRevisionId(): Long = revisionCounter.getAndIncrement()
    }
}
