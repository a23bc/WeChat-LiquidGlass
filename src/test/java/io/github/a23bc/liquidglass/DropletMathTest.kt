package io.github.a23bc.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * r38 item 1 group B: the file-level pure helpers of DropletDragController.kt
 * (ported from Glasmio's IosLoupeMotion.kt:26-29/298-388, NavigationTabMotion.kt
 * and GlassBottomBar.kt:588-597). Pure arithmetic -- no framework types, no
 * gesture state machine (that one needs the Choreographer/View stack and is
 * recorded as skipped in the round report).
 */
class DropletMathTest {

    @Test
    fun lerpFollowsTheAmountOrder() {
        // IosLoupeMotion.kt:298 loupeLerp(amount, from, to)
        assertEquals(10f, lerp(0f, 10f, 20f), 1e-6f)
        assertEquals(12.5f, lerp(0.25f, 10f, 20f), 1e-6f)
        assertEquals(20f, lerp(1f, 10f, 20f), 1e-6f)
    }

    @Test
    fun lerpTFollowsTheFractionOrder() {
        // NavigationTabMotion.kt:285-288/:299-306 style (fraction last); keeping
        // both lerp orders explicit is behavior-critical (DropletDragController.kt
        // doc comment).
        assertEquals(10f, lerpT(10f, 20f, 0f), 1e-6f)
        assertEquals(12.5f, lerpT(10f, 20f, 0.25f), 1e-6f)
        assertEquals(20f, lerpT(10f, 20f, 1f), 1e-6f)
    }

    @Test
    fun clampRespectsBounds() {
        assertEquals(5f, clamp(5f, 0f, 10f), 0f)
        assertEquals(0f, clamp(-3f, 0f, 10f), 0f)
        assertEquals(10f, clamp(11f, 0f, 10f), 0f)
        // inclusive edges
        assertEquals(0f, clamp(0f, 0f, 10f), 0f)
        assertEquals(10f, clamp(10f, 0f, 10f), 0f)
    }

    @Test
    fun clampFiniteFallsBackToNeutralOnNonFiniteInput() {
        // the envelope clamp: a poisoned series must never stretch the lens
        assertEquals(1f, clampFinite(Float.NaN, 0.6f, 1.3f), 0f)
        assertEquals(1f, clampFinite(Float.POSITIVE_INFINITY, 0.6f, 1.3f), 0f)
        assertEquals(1f, clampFinite(Float.NEGATIVE_INFINITY, 0.6f, 1.3f), 0f)
        // finite values clamp normally
        assertEquals(0.7f, clampFinite(0.7f, 0.6f, 1.3f), 0f)
        assertEquals(0.6f, clampFinite(0.1f, 0.6f, 1.3f), 0f)
        assertEquals(1.3f, clampFinite(9f, 0.6f, 1.3f), 0f)
    }

    @Test
    fun lowPassAlphaIsFrameRateCompensated() {
        // IosLoupeMotion.kt:26-29: one reference frame passes alpha through...
        assertEquals(0.3f, loupeLowPassAlpha(0.3f, 1f / 60f), 1e-5f)
        // ...zero (and negative, clamped) elapsed time filters nothing in...
        assertEquals(0f, loupeLowPassAlpha(0.3f, 0f), 1e-6f)
        assertEquals(0f, loupeLowPassAlpha(0.3f, -1f), 1e-6f)
        // ...and six frames catch up as 1 - 0.7^6.
        val sixFrames = loupeLowPassAlpha(0.3f, 6f / 60f)
        assertEquals((1 - Math.pow(0.7, 6.0)).toFloat(), sixFrames, 1e-5f)
        // elapsed clamps at MAX_FRAME_SECONDS (0.1s = 6 reference frames)
        assertEquals(sixFrames, loupeLowPassAlpha(0.3f, 10f), 1e-6f)
        // monotonic catch-up, never above 1
        var previous = -1f
        for (frame in 0..10) {
            val alpha = loupeLowPassAlpha(0.3f, frame * (1f / 60f))
            assertTrue("low-pass alpha must not regress at frame " + frame, alpha >= previous)
            assertTrue("low-pass alpha must stay <= 1", alpha <= 1f)
            previous = alpha
        }
    }

    @Test
    fun softClampPassesTheInteriorAndSaturatesWithinTheMargin() {
        val lower = 0.75f
        val upper = 1.15f
        val margin = (upper - lower) / 3f
        // interior (and the exact bounds) pass through untouched
        assertEquals(1f, loupeSoftClamp(1f, lower, upper), 1e-6f)
        assertEquals(lower, loupeSoftClamp(lower, lower, upper), 1e-6f)
        assertEquals(upper, loupeSoftClamp(upper, lower, upper), 1e-6f)
        // just outside: slightly beyond the bound, strictly inside bound+margin
        val above = loupeSoftClamp(upper + 10f * margin, lower, upper)
        assertTrue("above-bound result must exceed the bound", above > upper)
        assertTrue("above-bound result must stay inside bound+margin", above < upper + margin)
        val below = loupeSoftClamp(lower - 10f * margin, lower, upper)
        assertTrue("below-bound result must undercut the bound", below < lower)
        assertTrue("below-bound result must stay inside bound-margin", below > lower - margin)
        // extreme inputs: double tanh saturates at exactly +/-1.0, so the
        // asymptote is reached exactly there -- the bound must hold with <=/>=
        val far = loupeSoftClamp(upper + 1000f * margin, lower, upper)
        assertTrue("far above must not exceed bound+margin", far <= upper + margin)
        val farBelow = loupeSoftClamp(lower - 1000f * margin, lower, upper)
        assertTrue("far below must not undercut bound-margin", farBelow >= lower - margin)
        // degenerate range hard-clamps (margin <= 0 branch)
        assertEquals(1f, loupeSoftClamp(5f, 1f, 1f), 1e-6f)
        assertEquals(1f, loupeSoftClamp(0f, 1f, 1f), 1e-6f)
    }

    @Test
    fun bandIndexPicksTheSpanUnderTheFingerWithoutSnapping() {
        // three 100px tabs at 0/100/200 (GlassBottomBar.kt:588-597 onDrag band
        // semantics extracted into bandIndexAt): the finger's band wins, there
        // is NO magnetic snap to tab centres.
        val lefts = floatArrayOf(0f, 100f, 200f)
        val widths = floatArrayOf(100f, 100f, 100f)
        assertEquals(0, bandIndexAt(lefts, widths, -5f)) // left overflow -> first band
        assertEquals(0, bandIndexAt(lefts, widths, 0f))
        assertEquals(0, bandIndexAt(lefts, widths, 99.9f)) // near the edge: still band 0
        assertEquals(1, bandIndexAt(lefts, widths, 100f)) // half-open: the edge belongs to the next band
        assertEquals(1, bandIndexAt(lefts, widths, 199f))
        assertEquals(2, bandIndexAt(lefts, widths, 200f))
        assertEquals(2, bandIndexAt(lefts, widths, 350f)) // right overflow -> last tab
        // empty row keeps the old childCount-1 sentinel
        assertEquals(-1, bandIndexAt(floatArrayOf(), floatArrayOf(), 5f))
    }

    @Test
    fun bandIndexWithUnevenSpans() {
        // 58dp-style bar: uneven tab widths
        val lefts = floatArrayOf(0f, 88f, 240f)
        val widths = floatArrayOf(88f, 152f, 120f)
        assertEquals(0, bandIndexAt(lefts, widths, 87f))
        assertEquals(1, bandIndexAt(lefts, widths, 88f))
        assertEquals(1, bandIndexAt(lefts, widths, 239f))
        assertEquals(2, bandIndexAt(lefts, widths, 240f))
        assertEquals(2, bandIndexAt(lefts, widths, 999f))
    }

    @Test
    fun nullTabGeometryHelpersAreNeutral() {
        // centerOf/widthOf with a dead tab (View?): the zero geometry the
        // callers' clamp paths rely on
        assertEquals(0f, centerOf(null), 0f)
        assertEquals(0f, widthOf(null), 0f)
    }
}
