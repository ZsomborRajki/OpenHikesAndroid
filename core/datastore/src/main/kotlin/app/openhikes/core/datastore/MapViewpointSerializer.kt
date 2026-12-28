package app.openhikes.core.datastore

import androidx.datastore.core.Serializer
import java.io.InputStream
import java.io.OutputStream

/**
 * Protobuf DataStore serializer for the device-local [MapViewpointPreferences].
 */
object MapViewpointSerializer : Serializer<MapViewpointPreferences> {
    override val defaultValue: MapViewpointPreferences = MapViewpointPreferences.getDefaultInstance()

    override suspend fun readFrom(input: InputStream): MapViewpointPreferences =
        readPreferences("MapViewpointPreferences") { MapViewpointPreferences.parseFrom(input) }

    override suspend fun writeTo(t: MapViewpointPreferences, output: OutputStream) {
        t.writeTo(output)
    }
}
