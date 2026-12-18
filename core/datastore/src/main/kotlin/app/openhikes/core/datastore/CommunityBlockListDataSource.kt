package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.Serializer
import app.openhikes.core.model.BlockedHiker
import com.google.protobuf.InvalidProtocolBufferException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Typed Proto DataStore backing for the hikers blocked on this device. Reads and writes may throw
 * [java.io.IOException]; callers decide what a failure costs.
 */
class CommunityBlockListDataSource @Inject constructor(
    private val dataStore: DataStore<CommunityBlockListPreferences>
) {
    /** The blocked hikers, most recently blocked first. */
    val hikers: Flow<List<BlockedHiker>> = dataStore.data.map { prefs ->
        prefs.hikersList
            .filter { it.authorId.isNotBlank() }
            .map {
                BlockedHiker(authorId = it.authorId, name = it.name, blockedAtEpochMillis = it.blockedAtEpochMillis)
            }
            .sortedByDescending { it.blockedAtEpochMillis }
    }

    /** Blocks [hiker]; blocking someone already blocked keeps the first block. */
    suspend fun block(hiker: BlockedHiker) {
        dataStore.updateData { prefs ->
            if (prefs.hikersList.any { it.authorId == hiker.authorId }) {
                prefs
            } else {
                prefs.copy {
                    hikers.add(
                        blockedHikerEntry {
                            authorId = hiker.authorId
                            name = hiker.name
                            blockedAtEpochMillis = hiker.blockedAtEpochMillis
                        }
                    )
                }
            }
        }
    }

    suspend fun unblock(authorId: String) {
        dataStore.updateData { prefs ->
            val kept = prefs.hikersList.filterNot { it.authorId == authorId }
            prefs.copy {
                hikers.clear()
                hikers.addAll(kept)
            }
        }
    }

    suspend fun unblockAll() {
        dataStore.updateData { CommunityBlockListPreferences.getDefaultInstance() }
    }
}

/**
 * Protobuf DataStore serializer for the device-local [CommunityBlockListPreferences].
 */
object CommunityBlockListSerializer : Serializer<CommunityBlockListPreferences> {
    override val defaultValue: CommunityBlockListPreferences = CommunityBlockListPreferences.getDefaultInstance()

    override suspend fun readFrom(input: InputStream): CommunityBlockListPreferences = try {
        CommunityBlockListPreferences.parseFrom(input)
    } catch (exception: InvalidProtocolBufferException) {
        throw CorruptionException("Cannot read CommunityBlockListPreferences proto.", exception)
    }

    override suspend fun writeTo(t: CommunityBlockListPreferences, output: OutputStream) {
        t.writeTo(output)
    }
}
