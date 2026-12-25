package app.openhikes.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import app.openhikes.core.common.OpenHikesClock
import com.google.protobuf.InvalidProtocolBufferException
import java.io.InputStream
import java.io.OutputStream

/**
 * Protobuf DataStore serializer for [UserPreferences].
 */
object UserPreferencesSerializer : Serializer<UserPreferences> {
    override val defaultValue: UserPreferences = UserPreferences.getDefaultInstance()

    /**
     * Safe preferences standing in when the stored file cannot be read or is replaced after
     * corruption. Normal defaults stand in except the consent that sends a hike's line to
     * Wikimedia Commons, which is explicitly persisted as `false` so unreadable or repaired
     * settings never re-enable automatic searches until the hiker opts back in. *Background Trail
     * Tracking* counts as having gone off now, by [clock]: it may have been on, so the locations
     * measured before now may be ones it checked. Distinct from [defaultValue], which keeps both
     * unset so fresh installs and legacy files retain their default.
     */
    fun unreadableRecoveryValue(clock: OpenHikesClock): UserPreferences = UserPreferences.getDefaultInstance().copy {
        commonsPhotosEnabled = false
        backgroundTrailTrackingOffElapsedMillis = clock.monotonicMillis()
        backgroundTrailTrackingOffBootCount = clock.bootCount()
    }

    override suspend fun readFrom(input: InputStream): UserPreferences = try {
        UserPreferences.parseFrom(input)
    } catch (exception: InvalidProtocolBufferException) {
        throw CorruptionException("Cannot read UserPreferences proto.", exception)
    }

    override suspend fun writeTo(t: UserPreferences, output: OutputStream) {
        t.writeTo(output)
    }
}
