package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.datastore.ArmedTrailDataSource
import app.openhikes.core.model.ArmedTrail
import app.openhikes.core.model.ArmedTrailStore
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Proto DataStore-backed [ArmedTrailStore], kept in no-backup storage. A read that fails is no
 * arming, so nothing is watched for; a write that fails keeps what was stored and says so.
 */
@Singleton
internal class DataStoreArmedTrailStore @Inject constructor(
    private val dataSource: ArmedTrailDataSource,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ArmedTrailStore {
    override suspend fun read(): ArmedTrail? = withContext(ioDispatcher) {
        try {
            dataSource.read()
        } catch (_: IOException) {
            null
        }
    }

    override suspend fun write(armed: ArmedTrail?): Boolean = withContext(ioDispatcher) {
        try {
            dataSource.write(armed)
            true
        } catch (_: IOException) {
            false
        }
    }
}
