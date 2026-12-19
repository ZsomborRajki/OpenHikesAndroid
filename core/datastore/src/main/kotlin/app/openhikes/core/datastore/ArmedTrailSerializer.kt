package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import com.google.protobuf.InvalidProtocolBufferException
import java.io.InputStream
import java.io.OutputStream

/**
 * Protobuf DataStore serializer for the device-local [ArmedTrailPreferences].
 */
object ArmedTrailSerializer : Serializer<ArmedTrailPreferences> {
    override val defaultValue: ArmedTrailPreferences = ArmedTrailPreferences.getDefaultInstance()

    override suspend fun readFrom(input: InputStream): ArmedTrailPreferences = try {
        ArmedTrailPreferences.parseFrom(input)
    } catch (exception: InvalidProtocolBufferException) {
        throw CorruptionException("Cannot read ArmedTrailPreferences proto.", exception)
    }

    override suspend fun writeTo(t: ArmedTrailPreferences, output: OutputStream) {
        t.writeTo(output)
    }
}
