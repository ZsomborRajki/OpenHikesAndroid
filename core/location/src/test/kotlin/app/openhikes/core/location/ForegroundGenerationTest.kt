package app.openhikes.core.location

import app.openhikes.core.model.RouteProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class ForegroundGenerationTest : ForegroundHikeFixture() {
    private val restored = hike.copy(customName = "Restored", autoFollowEnabled = false)

    @Test
    fun aQueuedPreviewCannotStartAWalkOnAnIdenticalRestoredLine() = inDetail { app, busy ->
        busy.isHolding = true
        app.walk.attachForegroundHike(hike, profile)
        library.replaceHikes(emptyList())
        library.restoreHike(restored)
        busy.release()
        runCurrent()
        for (index in 0..3) emitPoint(app, index)
        assertThat(library.openWalk(hike.id)).isNull()
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(restored)
    }

    @Test
    fun backCanSubmitAnOldPreviewAfterRestoration() = inDetail { app, _ ->
        app.walk.detachForegroundHike(hike.id)
        runCurrent()
        library.restoreHike(restored)
        app.walk.attachForegroundHike(hike, profile)
        runCurrent()
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(restored)
    }

    @Test
    fun aVerificationReplyFromBeforeRestorationCannotRestoreFollow() = inDetail(timed = true) { app, _ ->
        val gate = CompletableDeferred<Unit>()
        library.nextHikeReadGate = gate
        library.commitRoute(hike)
        val old = hike.copy(route = hike.route.reversed())
        app.walk.attachForegroundHike(old, RouteProfile.from(old.route))
        runCurrent()
        assertThat(library.nextHikeReadGate).isNull()
        library.restoreHike(restored)
        gate.complete(Unit)
        runCurrent()
        for (index in 0..3) emitPoint(app, index)
        assertThat(library.openWalk(hike.id)).isNull()
        advanceTimeBy(5_000L)
        runCurrent()
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(restored)
    }

    @Test
    fun anEditCannotPromoteAWaitingPreviewFromBeforeRestoration() = inDetail { app, _ ->
        val gate = CompletableDeferred<Unit>()
        library.nextHikeReadGate = gate
        app.walk.onHikeRouteChanged(hike.id, hike.route.reversed())
        app.walk.attachForegroundHike(hike, profile)
        runCurrent()
        assertThat(library.nextHikeReadGate).isNull()
        library.restoreHike(restored)
        app.walk.onHikeRouteChanged(hike.id, hike.route)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(restored)
    }

    @Test
    fun aManualStartUsesTheRestoredTitleEvenWithAnIdenticalPreviewLine() = inDetail { app, _ ->
        library.restoreHike(restored)
        assertThat(app.walk.startByHand(hike.id)).isTrue()
        assertThat(app.walk.sessionState.value.walkedHikeTitle).isEqualTo(restored.displayTitle)
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(restored)
    }

    @Test
    fun aManualStartCannotCrossARestorationDuringItsRead() = inDetail { app, _ ->
        app.walk.restoreAtLaunch()
        val gate = CompletableDeferred<Unit>()
        library.nextHikeReadGate = gate
        val start = async { app.walk.startByHand(hike.id) }
        runCurrent()
        assertThat(library.nextHikeReadGate).isNull()
        library.restoreHike(restored)
        gate.complete(Unit)
        assertThat(start.await()).isFalse()
        assertThat(library.openWalk(hike.id)).isNull()
    }

    @Test
    fun aManualStartQueuedBeforeRestorationDoesNotBelongToTheRestoredHike() = inDetail { app, busy ->
        busy.isHolding = true
        val start = async { app.walk.startByHand(hike.id) }
        runCurrent()
        assertThat(start.isCompleted).isFalse()
        library.restoreHike(restored)
        busy.release()
        assertThat(start.await()).isFalse()
        assertThat(library.openWalk(hike.id)).isNull()
    }

    @Test
    fun aRestoredDetailReusesMetadataAndDepartureEvidenceWithinItsGeneration() = inDetail { app, _ ->
        library.restoreHike(hike)
        val generation = checkNotNull(library.hikeGeneration(hike.id))
        val reads = library.hikeReads
        app.walk.attachForegroundHike(hike, profile, generation)
        runCurrent()
        for (index in 0..2) emitPoint(app, index)
        val renamed = hike.copy(customName = "New name")
        library.replaceHikes(listOf(renamed))
        app.walk.attachForegroundHike(renamed, profile, generation)
        runCurrent()
        assertThat(library.hikeReads).isEqualTo(reads)
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(renamed)
        emitPoint(app, 3)
        assertThat(app.walk.sessionState.value.walkedHikeTitle).isEqualTo(renamed.displayTitle)
    }
}
