package app.openhikes.feature.places

import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.savedstate.serialization.encodeToSavedState
import app.openhikes.core.model.GeoCoordinate
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A saved draft either makes sense as a whole or is none, and the form opens anew. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AddHikePlaceDraftTest {
    @Test
    fun aDraftIsRestoredAsItWasSaved() {
        assertThat(restoredFrom(savedDraft())).isEqualTo(DRAFT)
        assertThat(AddHikePlaceDraft.restoredFrom(SavedStateHandle())).isNull()
    }

    @Test
    fun aDraftFromBeforePinAnchoringStillOpensWithTheCenterPin() {
        assertThat(restoredFrom(savedDraft { remove("isPinAnchored") })).isEqualTo(DRAFT)
    }

    @Test
    fun aDraftThatMakesNoSenseIsNone() {
        val broken = mapOf(
            "a latitude past the pole" to savedDraft { getBundle("coordinate")!!.putDouble("latitude", 90.5) },
            "a longitude that is no number" to
                savedDraft { getBundle("coordinate")!!.putDouble("longitude", Double.NaN) },
            "a place without an id" to savedDraft { putString("placeId", "") },
            "a photo named after another file" to savedDraft { photo().putString("id", "../databases/hikes") },
            "a photo without an id" to savedDraft { photo().remove("id") },
            "something that is no draft" to "draft"
        )

        for ((what, saved) in broken) {
            assertWithMessage(what).that(restoredFrom(saved)).isNull()
        }
    }

    private fun restoredFrom(saved: Any): AddHikePlaceDraft? =
        AddHikePlaceDraft.restoredFrom(SavedStateHandle(mapOf(AddHikePlaceDraft.KEY to saved)))

    private fun savedDraft(edit: Bundle.() -> Unit = {}): Bundle =
        encodeToSavedState(AddHikePlaceDraft.serializer(), DRAFT).apply(edit)

    private fun Bundle.photo(): Bundle = getBundle("photos")!!.getBundle("0")!!

    private companion object {
        val DRAFT = AddHikePlaceDraft(
            placeId = "6f1c1f0e-6c1c-4f0e-9d5e-0a7a53b2f7b1",
            name = "Windy Col",
            isNameTyped = true,
            symbolId = null,
            note = "",
            coordinate = GeoCoordinate(47.7212, 12.8295),
            photos = listOf(
                AddHikePlaceDraft.Photo(
                    id = "0d6d1c39-52a7-4ad5-8f0c-9c6a1d1b1e55",
                    capturedAtEpochMillis = 30_000L,
                    fromCamera = true,
                    assetLocalIdentifier = null
                )
            )
        )
    }
}
