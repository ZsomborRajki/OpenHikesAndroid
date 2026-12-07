package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CreationTipsAudienceTest {
    @Test
    fun emptyLibraryShowsCreationTipsAndUnloadedLibraryDoesNot() {
        val initial = CreationTipsAudience(isNewHiker = false)
        assertThat(initial.wantsTips).isFalse()

        val outcome = initial.onLibraryLoaded(holdsAHike = false)
        assertThat(outcome.retiresCreationTips).isFalse()
        assertThat(outcome.audience.wantsTips).isTrue()
    }

    @Test
    fun existingHikerLibraryRetiresCreationTipsAtOnce() {
        val initial = CreationTipsAudience(isNewHiker = false)

        val outcome = initial.onLibraryLoaded(holdsAHike = true)
        assertThat(outcome.retiresCreationTips).isTrue()
        assertThat(outcome.audience.wantsTips).isFalse()
    }

    @Test
    fun firstHikeBegunFromToolbarOnEmptyLibraryRetiresNeitherCreationTip() {
        val empty = CreationTipsAudience(isNewHiker = false)
            .onLibraryLoaded(holdsAHike = false)
            .audience

        val pillOutcome = empty.onCreationPillUsed()
        assertThat(pillOutcome.becameNewHiker).isTrue()
        assertThat(pillOutcome.audience.isNewHiker).isTrue()

        val afterSave = pillOutcome.audience.onLibraryLoaded(holdsAHike = true)
        assertThat(afterSave.retiresCreationTips).isFalse()
        assertThat(afterSave.audience.wantsTips).isTrue()
    }

    @Test
    fun persistedNewHikerStaysNewAcrossLaterLaunches() {
        val relaunched = CreationTipsAudience(isNewHiker = true)
        assertThat(relaunched.wantsTips).isTrue()

        val loaded = relaunched.onLibraryLoaded(holdsAHike = true)
        val pill = loaded.audience.onCreationPillUsed()

        assertThat(loaded.retiresCreationTips).isFalse()
        assertThat(loaded.audience.wantsTips).isTrue()
        assertThat(pill.becameNewHiker).isFalse()
    }

    @Test
    fun pillEstablishesNewHikerOnlyWhenLibraryIsKnownEmpty() {
        val unloaded = CreationTipsAudience(isNewHiker = false)
        val existing = CreationTipsAudience(isNewHiker = false)
            .onLibraryLoaded(holdsAHike = true)
            .audience

        assertThat(unloaded.onCreationPillUsed().becameNewHiker).isFalse()
        assertThat(existing.onCreationPillUsed().becameNewHiker).isFalse()
        assertThat(existing.wantsTips).isFalse()
    }

    @Test
    fun hikeImportedBeforePillIsUsedRetiresCreationTips() {
        val empty = CreationTipsAudience(isNewHiker = false)
            .onLibraryLoaded(holdsAHike = false)
            .audience

        val imported = empty.onLibraryLoaded(holdsAHike = true)
        assertThat(imported.retiresCreationTips).isTrue()
        assertThat(imported.audience.wantsTips).isFalse()
    }

    @Test
    fun repeatedUnchangedLibraryReportRetiresNothingAgain() {
        val loaded = CreationTipsAudience(isNewHiker = false)
            .onLibraryLoaded(holdsAHike = true)
            .audience

        val repeated = loaded.onLibraryLoaded(holdsAHike = true)
        assertThat(repeated.retiresCreationTips).isFalse()
        assertThat(repeated.audience).isEqualTo(loaded)
    }

    @Test
    fun recordingDraftDoesNotCountAsHikeInLibrary() {
        val draft = HikeSummary(
            id = HikeId("draft-1"),
            title = "Recording",
            distanceMeters = 0.0,
            dateEpochMillis = 1_000L,
            isRecording = true
        )
        val finished = draft.copy(id = HikeId("hike-1"), title = "Thumsee Loop", isRecording = false)

        assertThat(CreationTipsAudience.holdsAHike(emptyList())).isFalse()
        assertThat(CreationTipsAudience.holdsAHike(listOf(draft))).isFalse()
        assertThat(CreationTipsAudience.holdsAHike(listOf(draft, finished))).isTrue()

        val draftFull = Hike(
            id = draft.id,
            title = draft.title,
            distanceMeters = 0.0,
            dateEpochMillis = 1_000L,
            isRecording = true
        )
        val finishedFull = draftFull.copy(id = finished.id, title = finished.title, isRecording = false)
        assertThat(CreationTipsAudience.holdsAFinishedHike(emptyList())).isFalse()
        assertThat(CreationTipsAudience.holdsAFinishedHike(listOf(draftFull))).isFalse()
        assertThat(CreationTipsAudience.holdsAFinishedHike(listOf(draftFull, finishedFull))).isTrue()
    }
}
