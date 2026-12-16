package app.openhikes.core.common.vectortile

import java.io.ByteArrayOutputStream

private object MvtProtoFields {
    const val TILE_LAYERS = 3
    const val LAYER_NAME = 1
    const val LAYER_FEATURES = 2
    const val LAYER_KEYS = 3
    const val LAYER_VALUES = 4
    const val LAYER_EXTENT = 5
    const val LAYER_VERSION = 15
    const val FEATURE_ID = 1
    const val FEATURE_TAGS = 2
    const val FEATURE_TYPE = 3
    const val FEATURE_GEOMETRY = 4
    const val VALUE_STRING = 1
    const val VALUE_FLOAT = 2
    const val VALUE_DOUBLE = 3
    const val VALUE_INT = 4
    const val VALUE_UINT = 5
    const val VALUE_SINT = 6
    const val VALUE_BOOL = 7

    const val WIRE_VARINT = 0
    const val WIRE_FIXED64 = 1
    const val WIRE_LENGTH_DELIMITED = 2
    const val WIRE_FIXED32 = 5
    const val WIRE_TYPE_MASK = 0x7
    const val FIELD_SHIFT = 3
    const val VARINT_PAYLOAD_MASK = 0x7F
    const val VARINT_CONTINUATION = 0x80
    const val VARINT_STEP = 7
    const val MAX_VARINT_SHIFT = 63
    const val BYTE_MASK = 0xFF
    const val FLOAT_BYTES = 4
    const val DOUBLE_BYTES = 8
    const val BITS_PER_BYTE = 8
}

/**
 * Pure-JVM protobuf wire-format decoder for Mapbox Vector Tiles v2.1.
 */
internal object MvtWireReader {
    fun decode(bytes: ByteArray, layerNames: Set<String>?, propertyKeys: Set<String>?): MapboxVectorTile {
        if (bytes.isEmpty()) return MapboxVectorTile(emptyMap())
        val reader = ProtoReader(bytes, 0, bytes.size)
        val layers = LinkedHashMap<String, MvtLayer>()
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNumber = (tag shr MvtProtoFields.FIELD_SHIFT).toInt()
            val wireType = (tag and MvtProtoFields.WIRE_TYPE_MASK.toULong()).toInt()
            if (fieldNumber == MvtProtoFields.TILE_LAYERS && wireType == MvtProtoFields.WIRE_LENGTH_DELIMITED) {
                val slice = reader.readLengthDelimitedSlice()
                decodeLayer(slice, layerNames, propertyKeys)?.let { layers[it.name] = it }
            } else {
                reader.skip(wireType)
            }
        }
        return MapboxVectorTile(layers)
    }

    private fun decodeLayer(reader: ProtoReader, layerNames: Set<String>?, propertyKeys: Set<String>?): MvtLayer? {
        var name = ""
        var extent = MapboxVectorTile.DEFAULT_EXTENT
        val keys = ArrayList<String>()
        val valueSlices = ArrayList<ProtoReader>()
        val featureSlices = ArrayList<ProtoReader>()

        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val field = (tag shr MvtProtoFields.FIELD_SHIFT).toInt()
            val wireType = (tag and MvtProtoFields.WIRE_TYPE_MASK.toULong()).toInt()
            when (field) {
                MvtProtoFields.LAYER_NAME -> name = reader.readDelimitedString(wireType)
                MvtProtoFields.LAYER_FEATURES -> featureSlices.add(reader.readDelimitedSlice(wireType))
                MvtProtoFields.LAYER_KEYS -> keys.add(reader.readDelimitedString(wireType))
                MvtProtoFields.LAYER_VALUES -> valueSlices.add(reader.readDelimitedSlice(wireType))
                MvtProtoFields.LAYER_EXTENT -> extent = reader.readVarintExtent(wireType)
                else -> reader.skip(wireType)
            }
        }
        if (layerNames != null && name !in layerNames) return null
        if (extent <= 0) throw MapboxVectorTileException("Invalid layer extent: $extent")

        val values = valueSlices.map(MvtValueDecoder::decode)
        val keptKeys = keys.map { key -> propertyKeys == null || key in propertyKeys }
        val features = featureSlices.map { slice -> decodeFeature(slice, keys, values, keptKeys) }
        return MvtLayer(name = name, extent = extent, features = features)
    }

    private fun decodeFeature(
        reader: ProtoReader,
        keys: List<String>,
        values: List<MvtValue?>,
        keptKeys: List<Boolean>
    ): MvtFeature {
        var id: Long? = null
        var type = MvtGeometryType.UNKNOWN
        val tags = IntArrayBuilder()
        val geometry = IntArrayBuilder()

        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val field = (tag shr MvtProtoFields.FIELD_SHIFT).toInt()
            val wireType = (tag and MvtProtoFields.WIRE_TYPE_MASK.toULong()).toInt()
            when (field) {
                MvtProtoFields.FEATURE_ID -> {
                    if (wireType != MvtProtoFields.WIRE_VARINT) {
                        throw MapboxVectorTileException("Unexpected wire type for feature id")
                    }
                    id = reader.readVarint().toLong()
                }
                MvtProtoFields.FEATURE_TAGS -> reader.readPackedOrSingleUInt32(wireType, tags)
                MvtProtoFields.FEATURE_TYPE -> {
                    if (wireType != MvtProtoFields.WIRE_VARINT) {
                        throw MapboxVectorTileException("Unexpected wire type for geometry type")
                    }
                    type = MvtGeometryType.fromWireValue(reader.readVarint().toInt())
                }
                MvtProtoFields.FEATURE_GEOMETRY -> reader.readPackedOrSingleUInt32(wireType, geometry)
                else -> reader.skip(wireType)
            }
        }
        val properties = buildFeatureProperties(tags, keys, values, keptKeys)
        return MvtFeature(type = type, properties = properties, geometry = geometry.toArray(), id = id)
    }

    private fun buildFeatureProperties(
        tags: IntArrayBuilder,
        keys: List<String>,
        values: List<MvtValue?>,
        keptKeys: List<Boolean>
    ): Map<String, MvtValue> {
        if (tags.size % 2 != 0) throw MapboxVectorTileException("Feature tags must come in key/value pairs")
        val properties = LinkedHashMap<String, MvtValue>(tags.size / 2)
        var i = 0
        while (i < tags.size) {
            val keyIdx = tags[i]
            val valIdx = tags[i + 1]
            i += 2
            if (keyIdx !in keys.indices || valIdx !in values.indices) {
                throw MapboxVectorTileException("Feature tag index out of bounds")
            }
            if (keptKeys[keyIdx]) {
                values[valIdx]?.let { value -> properties[keys[keyIdx]] = value }
            }
        }
        return properties
    }
}

private object MvtValueDecoder {
    fun decode(reader: ProtoReader): MvtValue? {
        var value: MvtValue? = null
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val field = (tag shr MvtProtoFields.FIELD_SHIFT).toInt()
            val wireType = (tag and MvtProtoFields.WIRE_TYPE_MASK.toULong()).toInt()
            value = decodeField(reader, field, wireType) ?: value
        }
        return value
    }

    private fun decodeField(reader: ProtoReader, field: Int, wireType: Int): MvtValue? = when (field) {
        MvtProtoFields.VALUE_STRING -> MvtValue.Text(reader.readDelimitedString(wireType))
        MvtProtoFields.VALUE_FLOAT -> {
            requireWire(wireType, MvtProtoFields.WIRE_FIXED32)
            MvtValue.FloatNum(Float.fromBits(reader.readFixed32()))
        }
        MvtProtoFields.VALUE_DOUBLE -> {
            requireWire(wireType, MvtProtoFields.WIRE_FIXED64)
            MvtValue.DoubleNum(Double.fromBits(reader.readFixed64()))
        }
        MvtProtoFields.VALUE_INT -> {
            requireWire(wireType, MvtProtoFields.WIRE_VARINT)
            MvtValue.IntNum(reader.readVarint().toLong())
        }
        MvtProtoFields.VALUE_UINT -> {
            requireWire(wireType, MvtProtoFields.WIRE_VARINT)
            MvtValue.UintNum(reader.readVarint().toLong())
        }
        MvtProtoFields.VALUE_SINT -> {
            requireWire(wireType, MvtProtoFields.WIRE_VARINT)
            val raw = reader.readVarint()
            MvtValue.SintNum(((raw shr 1).toLong()) xor -(raw and 1UL).toLong())
        }
        MvtProtoFields.VALUE_BOOL -> {
            requireWire(wireType, MvtProtoFields.WIRE_VARINT)
            MvtValue.Bool(reader.readVarint() != 0UL)
        }
        else -> {
            reader.skip(wireType)
            null
        }
    }

    private fun requireWire(actual: Int, expected: Int) {
        if (actual != expected) throw MapboxVectorTileException("Unexpected value wire type $actual")
    }
}

/**
 * Growable unboxed `Int` list: a boxed `List<Int>` of a large tile's geometry costs about ten times
 * the tile's own bytes.
 */
private class IntArrayBuilder {
    private var items = IntArray(INITIAL_CAPACITY)
    var size: Int = 0
        private set

    fun add(value: Int) {
        if (size == items.size) items = items.copyOf(items.size * 2)
        items[size++] = value
    }

    operator fun get(index: Int): Int {
        if (index !in 0 until size) throw IndexOutOfBoundsException("Index $index out of $size")
        return items[index]
    }

    fun toArray(): IntArray = items.copyOf(size)

    private companion object {
        const val INITIAL_CAPACITY = 16
    }
}

private class ProtoReader(private val bytes: ByteArray, private var position: Int, private val end: Int) {
    fun hasRemaining(): Boolean = position < end

    fun readDelimitedString(wireType: Int): String {
        if (wireType != MvtProtoFields.WIRE_LENGTH_DELIMITED) {
            throw MapboxVectorTileException("Expected length-delimited string")
        }
        val slice = readLengthDelimitedSlice()
        return bytes.decodeToString(slice.position, slice.end)
    }

    fun readDelimitedSlice(wireType: Int): ProtoReader {
        if (wireType != MvtProtoFields.WIRE_LENGTH_DELIMITED) {
            throw MapboxVectorTileException("Expected length-delimited message")
        }
        return readLengthDelimitedSlice()
    }

    fun readVarintExtent(wireType: Int): Int {
        if (wireType != MvtProtoFields.WIRE_VARINT) {
            throw MapboxVectorTileException("Expected varint extent")
        }
        return readVarint().toInt()
    }

    fun readVarint(): ULong {
        var value = 0UL
        var shift = 0
        while (position < end) {
            val raw = bytes[position++].toInt() and MvtProtoFields.BYTE_MASK
            val payload = (raw and MvtProtoFields.VARINT_PAYLOAD_MASK).toULong()
            if (shift > MvtProtoFields.MAX_VARINT_SHIFT || payload > (ULong.MAX_VALUE shr shift)) {
                throw MapboxVectorTileException("Varint overflow in MVT stream")
            }
            value = value or (payload shl shift)
            if ((raw and MvtProtoFields.VARINT_CONTINUATION) == 0) return value
            shift += MvtProtoFields.VARINT_STEP
        }
        throw MapboxVectorTileException("Truncated varint in MVT stream")
    }

    fun readLengthDelimitedSlice(): ProtoReader {
        val len = readVarint()
        if (len > (end - position).toULong()) {
            throw MapboxVectorTileException("Truncated length-delimited field")
        }
        val start = position
        position += len.toInt()
        return ProtoReader(bytes, start, position)
    }

    fun readFixed32(): Int = readLittleEndian(MvtProtoFields.FLOAT_BYTES).toInt()

    fun readFixed64(): Long = readLittleEndian(MvtProtoFields.DOUBLE_BYTES)

    fun readPackedOrSingleUInt32(wireType: Int, into: IntArrayBuilder) {
        when (wireType) {
            MvtProtoFields.WIRE_VARINT -> into.add(readVarint().toInt())
            MvtProtoFields.WIRE_LENGTH_DELIMITED -> {
                val packed = readLengthDelimitedSlice()
                while (packed.hasRemaining()) {
                    into.add(packed.readVarint().toInt())
                }
            }
            else -> throw MapboxVectorTileException("Unexpected wire type $wireType for uint32 array")
        }
    }

    fun skip(wireType: Int) {
        when (wireType) {
            MvtProtoFields.WIRE_VARINT -> readVarint()
            MvtProtoFields.WIRE_FIXED64 -> advance(MvtProtoFields.DOUBLE_BYTES)
            MvtProtoFields.WIRE_LENGTH_DELIMITED -> {
                val len = readVarint()
                if (len > (end - position).toULong()) {
                    throw MapboxVectorTileException("Truncated skip length")
                }
                position += len.toInt()
            }
            MvtProtoFields.WIRE_FIXED32 -> advance(MvtProtoFields.FLOAT_BYTES)
            else -> throw MapboxVectorTileException("Unsupported wire type $wireType")
        }
    }

    private fun advance(count: Int) {
        if (count > end - position) throw MapboxVectorTileException("Truncated fixed-width field")
        position += count
    }

    private fun readLittleEndian(byteCount: Int): Long {
        if (byteCount > end - position) throw MapboxVectorTileException("Truncated fixed-width field")
        var acc = 0L
        for (i in 0 until byteCount) {
            val byteBits = bytes[position++].toLong() and MvtProtoFields.BYTE_MASK.toLong()
            acc = acc or (byteBits shl (i * MvtProtoFields.BITS_PER_BYTE))
        }
        return acc
    }
}

/**
 * Pure-JVM protobuf wire-format encoder for Mapbox Vector Tiles v2.1.
 */
internal object MvtWireWriter {
    fun encode(tile: MapboxVectorTile): ByteArray {
        if (tile.layers.isEmpty()) return ByteArray(0)
        val out = ByteArrayOutputStream()
        for (layer in tile.layers.values) {
            ProtoWriter.writeLengthDelimited(out, MvtProtoFields.TILE_LAYERS, encodeLayer(layer))
        }
        return out.toByteArray()
    }

    private fun encodeLayer(layer: MvtLayer): ByteArray {
        val keyIndices = LinkedHashMap<String, Int>()
        val valueIndices = LinkedHashMap<MvtValue, Int>()
        val out = ByteArrayOutputStream()
        ProtoWriter.writeVarintField(out, MvtProtoFields.LAYER_VERSION, MapboxVectorTile.LAYER_VERSION.toULong())
        ProtoWriter.writeStringField(out, MvtProtoFields.LAYER_NAME, layer.name)

        for (feature in layer.features) {
            val tags = IntArray(feature.properties.size * 2)
            var idx = 0
            for ((key, value) in feature.properties) {
                tags[idx++] = keyIndices.getOrPut(key) { keyIndices.size }
                tags[idx++] = valueIndices.getOrPut(value) { valueIndices.size }
            }
            ProtoWriter.writeLengthDelimited(out, MvtProtoFields.LAYER_FEATURES, encodeFeature(feature, tags))
        }
        for (key in keyIndices.keys) {
            ProtoWriter.writeStringField(out, MvtProtoFields.LAYER_KEYS, key)
        }
        for (value in valueIndices.keys) {
            ProtoWriter.writeLengthDelimited(out, MvtProtoFields.LAYER_VALUES, encodeValue(value))
        }
        ProtoWriter.writeVarintField(out, MvtProtoFields.LAYER_EXTENT, layer.extent.toULong())
        return out.toByteArray()
    }

    private fun encodeFeature(feature: MvtFeature, tags: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        feature.id?.let { ProtoWriter.writeVarintField(out, MvtProtoFields.FEATURE_ID, it.toULong()) }
        if (tags.isNotEmpty()) {
            ProtoWriter.writePackedUInt32(out, MvtProtoFields.FEATURE_TAGS, tags)
        }
        ProtoWriter.writeVarintField(out, MvtProtoFields.FEATURE_TYPE, feature.type.wireValue.toULong())
        if (feature.geometry.isNotEmpty()) {
            ProtoWriter.writePackedUInt32(out, MvtProtoFields.FEATURE_GEOMETRY, feature.geometry)
        }
        return out.toByteArray()
    }

    private fun encodeValue(value: MvtValue): ByteArray {
        val out = ByteArrayOutputStream()
        when (value) {
            is MvtValue.Text -> ProtoWriter.writeStringField(out, MvtProtoFields.VALUE_STRING, value.value)
            is MvtValue.FloatNum -> ProtoWriter.writeFixed32(out, MvtProtoFields.VALUE_FLOAT, value.value.toRawBits())
            is MvtValue.DoubleNum -> ProtoWriter.writeFixed64(out, MvtProtoFields.VALUE_DOUBLE, value.value.toRawBits())
            is MvtValue.IntNum -> ProtoWriter.writeVarintField(out, MvtProtoFields.VALUE_INT, value.value.toULong())
            is MvtValue.UintNum -> ProtoWriter.writeVarintField(out, MvtProtoFields.VALUE_UINT, value.value.toULong())
            is MvtValue.SintNum -> {
                val zz = ((value.value shl 1) xor (value.value shr Long.SIZE_BITS - 1)).toULong()
                ProtoWriter.writeVarintField(out, MvtProtoFields.VALUE_SINT, zz)
            }
            is MvtValue.Bool -> ProtoWriter.writeVarintField(
                out,
                MvtProtoFields.VALUE_BOOL,
                if (value.value) 1UL else 0UL
            )
        }
        return out.toByteArray()
    }
}

private object ProtoWriter {
    fun writeTag(out: ByteArrayOutputStream, field: Int, wireType: Int) {
        writeRawVarint(out, ((field.toULong()) shl MvtProtoFields.FIELD_SHIFT) or wireType.toULong())
    }

    fun writeVarintField(out: ByteArrayOutputStream, field: Int, value: ULong) {
        writeTag(out, field, MvtProtoFields.WIRE_VARINT)
        writeRawVarint(out, value)
    }

    fun writeStringField(out: ByteArrayOutputStream, field: Int, value: String) {
        writeLengthDelimited(out, field, value.encodeToByteArray())
    }

    fun writeLengthDelimited(out: ByteArrayOutputStream, field: Int, bytes: ByteArray) {
        writeTag(out, field, MvtProtoFields.WIRE_LENGTH_DELIMITED)
        writeRawVarint(out, bytes.size.toULong())
        out.write(bytes)
    }

    fun writePackedUInt32(out: ByteArrayOutputStream, field: Int, values: IntArray) {
        val packed = ByteArrayOutputStream(values.size * 2)
        for (value in values) {
            writeRawVarint(packed, value.toUInt().toULong())
        }
        writeLengthDelimited(out, field, packed.toByteArray())
    }

    fun writeFixed32(out: ByteArrayOutputStream, field: Int, bits: Int) {
        writeTag(out, field, MvtProtoFields.WIRE_FIXED32)
        for (i in 0 until MvtProtoFields.FLOAT_BYTES) {
            out.write((bits ushr (i * MvtProtoFields.BITS_PER_BYTE)) and MvtProtoFields.BYTE_MASK)
        }
    }

    fun writeFixed64(out: ByteArrayOutputStream, field: Int, bits: Long) {
        writeTag(out, field, MvtProtoFields.WIRE_FIXED64)
        for (i in 0 until MvtProtoFields.DOUBLE_BYTES) {
            val shift = i * MvtProtoFields.BITS_PER_BYTE
            out.write(((bits ushr shift) and MvtProtoFields.BYTE_MASK.toLong()).toInt())
        }
    }

    private fun writeRawVarint(out: ByteArrayOutputStream, value: ULong) {
        var remaining = value
        while (true) {
            val low = (remaining and MvtProtoFields.VARINT_PAYLOAD_MASK.toULong()).toInt()
            remaining = remaining shr MvtProtoFields.VARINT_STEP
            if (remaining == 0UL) {
                out.write(low)
                return
            }
            out.write(low or MvtProtoFields.VARINT_CONTINUATION)
        }
    }
}
