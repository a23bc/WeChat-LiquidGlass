package io.github.a23bc.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * r38 item 1 group C: the r37 transition gate/scrim truth tables, extracted
 * verbatim from LiquidGlassApp's beginTransition() click handler and the
 * covered-scene painter. Scene codes per consult-r37-code §2.6: 0=off,
 * 1=list scene, 2=detail scene; the gate flips push/pop and the retiring
 * sampler resets it to 0 (the sampler coroutine itself needs the Compose
 * frame clock + coroutine scope and is recorded as skipped in the report).
 */
class TransitionGateTest {

    @Test
    fun blockDirCodesPushAndPop() {
        assertEquals(1, blockDirCode(true)) // push: block the list scene
        assertEquals(2, blockDirCode(false)) // pop: block the detail scene
    }

    @Test
    fun sceneCodesMatchTheGate() {
        assertEquals(1, sceneBlockCode(false)) // covered list scene
        assertEquals(2, sceneBlockCode(true)) // open detail scene
        // the only route to 0 (off) is the sampler's explicit reset, not either
        // direction of a flip
        assertNotEquals(0, blockDirCode(true))
        assertNotEquals(0, blockDirCode(false))
        assertNotEquals(0, sceneBlockCode(true))
        assertNotEquals(0, sceneBlockCode(false))
    }

    @Test
    fun pushRampsScrimUpAndPopFadesIt() {
        // push (coverDir=true): 0 -> physical*0.1
        assertEquals(0f, iosScrimAlpha(open = false, transitioning = true, coverDir = true, physical = 0f), 1e-6f)
        assertEquals(0.05f, iosScrimAlpha(open = false, transitioning = true, coverDir = true, physical = 0.5f), 1e-6f)
        assertEquals(0.1f, iosScrimAlpha(open = false, transitioning = true, coverDir = true, physical = 1f), 1e-6f)
        // pop (coverDir=false): 0.1 -> (1-physical)*0.1
        assertEquals(0.1f, iosScrimAlpha(open = false, transitioning = true, coverDir = false, physical = 0f), 1e-6f)
        assertEquals(0.05f, iosScrimAlpha(open = false, transitioning = true, coverDir = false, physical = 0.5f), 1e-6f)
        assertEquals(0f, iosScrimAlpha(open = false, transitioning = true, coverDir = false, physical = 1f), 1e-6f)
    }

    @Test
    fun settledAndTopSceneScrimIsZero() {
        // settled (not transitioning): always 0 regardless of direction/phase
        assertEquals(0f, iosScrimAlpha(open = false, transitioning = false, coverDir = true, physical = 0.7f), 0f)
        assertEquals(0f, iosScrimAlpha(open = false, transitioning = false, coverDir = false, physical = 0.7f), 0f)
        // the open (top-z) scene never carries the dim, mid-transition or not
        assertEquals(0f, iosScrimAlpha(open = true, transitioning = true, coverDir = true, physical = 0.5f), 0f)
        assertEquals(0f, iosScrimAlpha(open = true, transitioning = true, coverDir = false, physical = 0.5f), 0f)
    }

    @Test
    fun scrimIsBoundedContinuousAndPhaseLockedWithTheSpring() {
        // physical is iosNavigationPosition's output: the [0, 1] domain is
        // stepped exactly here (float accumulation would drift past 1 and push
        // the pop formula negative).
        var previousPush = -1f
        for (step in 0..20) {
            val fraction = step / 20f
            val push = iosScrimAlpha(open = false, transitioning = true, coverDir = true, physical = fraction)
            val pop = iosScrimAlpha(open = false, transitioning = true, coverDir = false, physical = fraction)
            assertTrue("push scrim out of [0, 0.1] at " + fraction, push in 0f..(0.1f + 1e-6f))
            assertTrue("pop scrim out of [0, 0.1] at " + fraction, pop in 0f..(0.1f + 1e-6f))
            assertTrue("push scrim must not regress with physical", push >= previousPush - 1e-6f)
            // pop mirrors push: push(p) + pop(p) == 0.1 for every phase
            assertEquals(0.1f, push + pop, 1e-5f)
            previousPush = push
        }
        // phase lock with the slide: physical is iosNavigationPosition's output
        // on the real transition clock, so the scrim inherits its endpoints
        val duration = IosNavigationFloatSpring.getDurationNanos(0f, 1440f, 0f)
        assertEquals(0f, iosScrimAlpha(false, true, true, iosNavigationPosition(0f, duration)), 0f)
        assertEquals(0.1f, iosScrimAlpha(false, true, true, iosNavigationPosition(1f, duration)), 1e-3f)
    }
}
