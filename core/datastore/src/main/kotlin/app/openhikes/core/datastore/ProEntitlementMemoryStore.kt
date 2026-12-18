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

/** The last answer Google Play gave about OpenHikes Pro, as remembered across launches. */
sealed interface RememberedProAnswer {
    /** Play has not answered on this install, or what it said could not be read. */
    data object None : RememberedProAnswer

    /** Play's last answer: this account does not hold Pro. */
    data object NotEntitled : RememberedProAnswer

    /** Play's last answer: this account holds Pro, as of [answeredAtEpochMillis]. */
    data class Entitled(val answeredAtEpochMillis: Long) : RememberedProAnswer
}

/**
 * Remembers Google Play's last answer about OpenHikes Pro, across launches.
 *
 * Reads and writes may throw [java.io.IOException]; callers decide what a failure costs.
 */
interface ProEntitlementMemoryStore {
    /** The last answer Play gave on this install. */
    suspend fun lastAnswer(): RememberedProAnswer

    /** Records Play's latest answer, given at [atEpochMillis]. */
    suspend fun remember(isEntitled: Boolean, atEpochMillis: Long)
}

/**
 * Proto DataStore-backed [ProEntitlementMemoryStore], kept in `noBackupFilesDir`.
 */
@Singleton
class ProtoProEntitlementMemoryStore @Inject constructor(private val dataStore: DataStore<ProEntitlementMemory>) :
    ProEntitlementMemoryStore {
    override suspend fun lastAnswer(): RememberedProAnswer {
        val memory = dataStore.data.first()
        return when {
            memory.remembersNotEntitled -> RememberedProAnswer.NotEntitled
            memory.entitledAnsweredAtEpochMillis > 0L ->
                RememberedProAnswer.Entitled(memory.entitledAnsweredAtEpochMillis)
            else -> RememberedProAnswer.None
        }
    }

    override suspend fun remember(isEntitled: Boolean, atEpochMillis: Long) {
        dataStore.updateData { memory ->
            memory.copy {
                remembersNotEntitled = !isEntitled
                entitledAnsweredAtEpochMillis = if (isEntitled) atEpochMillis else 0L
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
