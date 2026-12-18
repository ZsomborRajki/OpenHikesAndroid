package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.Serializer
import com.google.protobuf.InvalidProtocolBufferException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * Remembers only Google Play's negative answer about OpenHikes Pro, across launches.
 *
 * Reads and writes may throw [java.io.IOException]; callers decide what a failure costs.
 */
interface ProEntitlementMemoryStore {
    /** Whether the last answer Play gave was that this account does not hold Pro. */
    suspend fun remembersNotEntitled(): Boolean

    /** Records the latest answer: a "no" is remembered, a "yes" forgets it. */
    suspend fun remember(isEntitled: Boolean)
}

/**
 * Proto DataStore-backed [ProEntitlementMemoryStore], kept in `noBackupFilesDir`.
 */
@Singleton
class ProtoProEntitlementMemoryStore @Inject constructor(private val dataStore: DataStore<ProEntitlementMemory>) :
    ProEntitlementMemoryStore {
    override suspend fun remembersNotEntitled(): Boolean = dataStore.data.first().remembersNotEntitled

    override suspend fun remember(isEntitled: Boolean) {
        dataStore.updateData { memory ->
            if (memory.remembersNotEntitled == !isEntitled) {
                memory
            } else {
                memory.copy { remembersNotEntitled = !isEntitled }
            }
        }
    }
}

/**
 * Protobuf DataStore serializer for [ProEntitlementMemory].
 */
object ProEntitlementMemorySerializer : Serializer<ProEntitlementMemory> {
    override val defaultValue: ProEntitlementMemory = ProEntitlementMemory.getDefaultInstance()

    override suspend fun readFrom(input: InputStream): ProEntitlementMemory = try {
        ProEntitlementMemory.parseFrom(input)
    } catch (exception: InvalidProtocolBufferException) {
        throw CorruptionException("Cannot read ProEntitlementMemory proto.", exception)
    }

    override suspend fun writeTo(t: ProEntitlementMemory, output: OutputStream) {
        t.writeTo(output)
    }
}
