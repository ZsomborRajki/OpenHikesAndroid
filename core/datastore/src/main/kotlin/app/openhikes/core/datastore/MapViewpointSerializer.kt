package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import com.google.protobuf.InvalidProtocolBufferException
import java.io.InputStream
import java.io.OutputStream

/**
 * Protobuf DataStore serializer for the device-local [MapViewpointPreferences].
 */
object MapViewpointSerializer : Serializer<MapViewpointPreferences> {
    override val defaultValue: MapViewpointPreferences = MapViewpointPreferences.getDefaultInstance()

    override suspend fun readFrom(input: InputStream): MapViewpointPreferences = try {
        MapViewpointPreferences.parseFrom(input)
    } catch (exception: InvalidProtocolBufferException) {
        throw CorruptionException("Cannot read MapViewpointPreferences proto.", exception)
    }

    override suspend fun writeTo(t: MapViewpointPreferences, output: OutputStream) {
        t.writeTo(output)
    }
}
