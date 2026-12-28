package app.openhikes.core.datastore

import androidx.datastore.core.Serializer
import java.io.InputStream
import java.io.OutputStream

/**
 * Protobuf DataStore serializer for device-local [FirstRunTipsPreferences].
 */
object FirstRunTipsSerializer : Serializer<FirstRunTipsPreferences> {
    override val defaultValue: FirstRunTipsPreferences = FirstRunTipsPreferences.getDefaultInstance()

    override suspend fun readFrom(input: InputStream): FirstRunTipsPreferences =
        readPreferences("FirstRunTipsPreferences") { FirstRunTipsPreferences.parseFrom(input) }

    override suspend fun writeTo(t: FirstRunTipsPreferences, output: OutputStream) {
        t.writeTo(output)
    }
}
