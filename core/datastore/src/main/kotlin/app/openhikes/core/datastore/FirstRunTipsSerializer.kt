package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import com.google.protobuf.InvalidProtocolBufferException
import java.io.InputStream
import java.io.OutputStream

/**
 * Protobuf DataStore serializer for device-local [FirstRunTipsPreferences].
 */
object FirstRunTipsSerializer : Serializer<FirstRunTipsPreferences> {
    override val defaultValue: FirstRunTipsPreferences = FirstRunTipsPreferences.getDefaultInstance()

    override suspend fun readFrom(input: InputStream): FirstRunTipsPreferences = try {
        FirstRunTipsPreferences.parseFrom(input)
    } catch (exception: InvalidProtocolBufferException) {
        throw CorruptionException("Cannot read FirstRunTipsPreferences proto.", exception)
    }

    override suspend fun writeTo(t: FirstRunTipsPreferences, output: OutputStream) {
        t.writeTo(output)
    }
}
