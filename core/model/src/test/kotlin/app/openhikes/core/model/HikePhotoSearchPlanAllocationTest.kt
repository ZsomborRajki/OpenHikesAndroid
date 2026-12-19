package app.openhikes.core.model

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt-in allocation measurement behind [HikePhotoSearchPlan] reuse across a photo selection, never
 * part of the gate: it runs only with `OPENHIKES_MEASURE_PHOTO_PLAN=1` in the environment and
 * prints its numbers. The deterministic build-count tests in `:core:data` guard the behavior.
 */
class HikePhotoSearchPlanAllocationTest {
    @Test
    fun measureAllocations() {
        assumeTrue(System.getenv("OPENHIKES_MEASURE_PHOTO_PLAN") == "1")
        val route = List(50_000) { i ->
            RouteCoordinate(
                latitude = 47.0 + i * 0.00001,
                longitude = 11.0,
                elevationMeters = 820.0,
                timestampEpochMillis = 1_700_000_000_000L + i * 1_000L
            )
        }
        val threadBean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val tid = Thread.currentThread().threadId()

        repeat(3) {
            HikePhotoSearchPlan.build(route, emptyList(), profileRoute = true).fingerprint
            HikePhotoSearchPlan.fingerprint(route, emptyList())
        }

        val before20Builds = threadBean.getThreadAllocatedBytes(tid)
        var fp1 = 0L
        repeat(20) {
            fp1 = HikePhotoSearchPlan.build(route, emptyList(), profileRoute = true).fingerprint
        }
        val alloc20Builds = threadBean.getThreadAllocatedBytes(tid) - before20Builds

        val before1Build9Fp = threadBean.getThreadAllocatedBytes(tid)
        val plan = HikePhotoSearchPlan.build(route, emptyList(), profileRoute = true)
        var fp2 = plan.fingerprint
        repeat(9) {
            fp2 = HikePhotoSearchPlan.fingerprint(route, emptyList())
        }
        val alloc1Build9Fp = threadBean.getThreadAllocatedBytes(tid) - before1Build9Fp

        val before10Fp = threadBean.getThreadAllocatedBytes(tid)
        var fp3 = 0L
        repeat(10) {
            fp3 = HikePhotoSearchPlan.fingerprint(route, emptyList())
        }
        val alloc10Fp = threadBean.getThreadAllocatedBytes(tid) - before10Fp

        assertEquals(fp1, fp2)
        assertEquals(fp1, fp3)
        println("ALLOC_MEASURE: 20_builds=$alloc20Builds 1_build_9_fp=$alloc1Build9Fp 10_fp=$alloc10Fp")
    }
}
