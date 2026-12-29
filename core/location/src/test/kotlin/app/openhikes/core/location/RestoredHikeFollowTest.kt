package app.openhikes.core.location

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RestoredHikeFollowTest : ForegroundHikeFixture() {
    @Test
    fun aRestoredLineCanAutoStartAfterTheDeletedCopyWasEnded() = inDetail { app, busy ->
        assertThat(app.walk.startByHand(hike.id)).isTrue()
        app.walk.endWalk()
        for (index in 0..3) emitPoint(app, index)
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()

        library.replaceHikes(emptyList())
        busy.isHolding = true
        app.walk.onHikeDeleted(hike.id)
        busy.isHolding = false
        library.restoreHike(hike)
        app.walk.attachForegroundHike(hike, profile, library.hikeGeneration(hike.id))
        runCurrent()
        busy.release()
        runCurrent()

        for (index in 0..3) emitPoint(app, index)
        assertThat(app.walk.sessionState.value.walkedHikeId).isEqualTo(hike.id)
        assertThat(library.openWalk(hike.id)).isNotNull()
    }

    @Test
    fun aRestoredLineNeedsFreshArrivalEvidenceEvenWhenTheDeletionIsLate() = inDetail { app, busy ->
        app.walk.detachForegroundHike(hike.id)
        app.walk.onAppBackgrounded()
        runCurrent()
        assertThat(app.walk.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
        for (index in 0..2) emitPoint(app, index)
        library.replaceHikes(emptyList())
        busy.isHolding = true
        app.walk.onHikeDeleted(hike.id)
        busy.isHolding = false
        library.restoreHike(hike)
        emitPoint(app, 3)
        assertThat(app.walk.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(library.openWalk(hike.id)).isNull()
        assertThat(app.walk.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
        busy.release()
        runCurrent()
        assertThat(app.walk.sessionState.value.isConfirmingArrival).isTrue()
        for (index in 0..3) emitPoint(app, index)
        assertThat(library.openWalk(hike.id)).isNotNull()
    }

    @Test
    fun aCheckpointReplyAfterARestoreDoesNotAdoptTheRestoredGeneration() = inDetail { app, _ ->
        app.walk.restoreAtLaunch()
        val reply = CompletableDeferred<Unit>()
        library.walkReplies.add(reply)
        val start = async { app.walk.startByHand(hike.id) }
        runCurrent()
        assertThat(library.openWalk(hike.id)).isNotNull()
        library.replaceHikes(emptyList())
        app.walk.onHikeDeleted(hike.id)
        library.restoreHike(hike)
        reply.complete(Unit)
        start.await()
        runCurrent()
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        assertThat(library.openWalk(hike.id)).isNull()
    }

    @Test
    fun aRestoreKeepsItsOwnFollowChoiceButDoesNotInheritTheDeletedWalk() = inDetail { app, busy ->
        assertThat(app.walk.setAutoFollowEnabled(hike.id, false)).isTrue()
        assertThat(app.walk.startByHand(hike.id)).isTrue()
        library.replaceHikes(emptyList())
        busy.isHolding = true
        app.walk.onHikeDeleted(hike.id)
        busy.isHolding = false
        val restored = hike.copy(customName = "Restored", autoFollowEnabled = true)
        library.restoreHike(restored)
        app.walk.attachForegroundHike(restored, profile)
        runCurrent()
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(restored)

        busy.release()
        runCurrent()
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        assertThat(library.openWalk(hike.id)).isNull()
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(restored)
    }

    @Test
    fun aDelayedDeletionKeepsTheRestoredTrailAndItsNewWalk() = inDetail { app, busy ->
        library.replaceHikes(emptyList())
        busy.isHolding = true
        app.walk.onHikeDeleted(hike.id)
        busy.isHolding = false
        val restored = hike.copy(customName = "Restored")
        library.restoreHike(restored)
        app.walk.attachForegroundHike(restored, profile)
        runCurrent()
        assertThat(app.walk.startByHand(hike.id)).isTrue()
        val checkpoint = checkNotNull(library.openWalk(hike.id))

        busy.release()
        runCurrent()
        assertThat(library.openWalk(hike.id)).isEqualTo(checkpoint)
        assertThat(app.walk.sessionState.value.walkedHikeId).isEqualTo(hike.id)
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(restored)
    }
}
