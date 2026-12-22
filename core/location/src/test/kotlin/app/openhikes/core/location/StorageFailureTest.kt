package app.openhikes.core.location

import android.system.ErrnoException
import android.system.OsConstants
import app.openhikes.core.model.RecordingFailure
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StorageFailureTest {
    @Test
    fun aFullPhoneIsToldFromAnyOtherWriteThatFailed() {
        assertThat(journalError(ErrnoException("write", OsConstants.ENOSPC)).isPhoneFull).isTrue()
        assertThat(journalError(ErrnoException("write", OsConstants.EDQUOT)).isPhoneFull).isTrue()
        assertThat(journalError(ErrnoException("write", OsConstants.EACCES)).isPhoneFull).isFalse()
        assertThat(journalError(null).isPhoneFull).isFalse()
    }

    @Test
    fun theDetailIsTheErrorsOwnOrElseWhatWasBeingDone() {
        assertThat(IOException("Broken").toStorageFailure("Pause failed"))
            .isEqualTo(RecordingFailure.Storage("Broken"))
        assertThat(IOException().toStorageFailure("Pause failed"))
            .isEqualTo(RecordingFailure.Storage("Pause failed"))
    }

    /** As the journal hands on what a write ran into: Android's errno inside the stream's own exception. */
    private fun journalError(errno: ErrnoException?): RecordingFailure.Storage =
        TrackJournalException.Io("Unable to append", IOException("write failed", errno)).toStorageFailure("Unused")
}
