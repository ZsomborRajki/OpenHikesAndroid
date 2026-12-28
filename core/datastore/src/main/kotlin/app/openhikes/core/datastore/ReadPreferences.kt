package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import com.google.protobuf.InvalidProtocolBufferException

/** Protobuf wraps stream failures too. Only malformed bytes may trigger DataStore's file replacement. */
internal inline fun <T> readPreferences(name: String, parse: () -> T): T = try {
    parse()
} catch (exception: InvalidProtocolBufferException) {
    throw exception.unwrapIOException().takeUnless { it === exception }
        ?: CorruptionException("Cannot read $name proto.", exception)
}
