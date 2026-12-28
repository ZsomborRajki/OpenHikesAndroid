package app.openhikes.core.datastore

import androidx.datastore.core.Serializer
import java.io.InputStream
import java.io.OutputStream

/**
 * Protobuf DataStore serializer for the device-local [ArmedTrailPreferences].
 */
object ArmedTrailSerializer : Serializer<ArmedTrailPreferences> {
    override val defaultValue: ArmedTrailPreferences = ArmedTrailPreferences.getDefaultInstance()

    override suspend fun readFrom(input: InputStream): ArmedTrailPreferences =
        readPreferences("ArmedTrailPreferences") { ArmedTrailPreferences.parseFrom(input) }

    override suspend fun writeTo(t: ArmedTrailPreferences, output: OutputStream) {
        t.writeTo(output)
    }
}
