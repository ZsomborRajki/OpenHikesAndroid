package app.openhikes.core.location

import app.openhikes.core.model.RecordingPoint
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Which kind of height a track file holds ([TrackJournalCodec]): above sea level, as its header then
 * says, or, in one of an earlier app version, above the WGS84 ellipsoid.
 */
internal object TrackHeights {
    const val ABOVE_SEA_LEVEL: Short = 1
    private const val HEADER_OFFSET = 6
    private const val OFFSET_IN_RECORD = 24

    fun areAboveSeaLevel(header: ByteArray): Boolean = header.size >= TrackJournalCodec.HEADER_BYTE_COUNT &&
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getShort(HEADER_OFFSET) == ABOVE_SEA_LEVEL

    /**
     * The track in [bytes] with the height of each point as [heightOf] gives it, and a header that
     * says so; [bytes] itself when its heights are above sea level already. Nothing else in it
     * changes, records that cannot be read and a torn tail included.
     */
    fun aboveSeaLevel(bytes: ByteArray, heightOf: (RecordingPoint) -> Double?): ByteArray {
        if (bytes.size < TrackJournalCodec.HEADER_BYTE_COUNT || areAboveSeaLevel(bytes)) return bytes
        val changed = bytes.copyOf()
        val buffer = ByteBuffer.wrap(changed).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putShort(HEADER_OFFSET, ABOVE_SEA_LEVEL)
        for (record in TrackJournalCodec.decodeIndexedRecords(bytes)) {
            val recordOffset =
                TrackJournalCodec.HEADER_BYTE_COUNT + record.physicalIndex * TrackJournalCodec.RECORD_BYTE_COUNT
            buffer.putFloat(recordOffset + OFFSET_IN_RECORD, heightOf(record.point)?.toFloat() ?: Float.NaN)
        }
        return changed
    }
}
