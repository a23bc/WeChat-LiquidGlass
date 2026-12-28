package io.github.a23bc.liquidglass

import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * r38 item 1 group B: ViewGeom's geometry helpers (ViewGeom.kt) -- the JVM
 * testable subset.
 *
 * SKIP recorded per the round brief ("勿强行 mock 框架"): the tree-walking
 * cases (multi-level offset sums, parent-scroll subtraction, cumulative scale
 * across ancestors, non-descendant rejection) need a fabricated View tree, and
 * on the compileSdk 37.1 stub surface View.getLeft/getTop/getParent/
 * getScrollX/getScrollY are FINAL (verified with javap against
 * F:/Android/SDK/platforms/android-37/android.jar) and View does not implement
 * ViewParent, so a fake subclass cannot override them. The stub's default
 * getParent() is null, which ViewGeom.kt:74/:97 implicitly treat as non-null
 * (platform-type assignment into ViewParent), so any parent touch NPEs on the
 * JVM. Fabricating a tree would need Robolectric-style framework mocking,
 * which is out of scope. What stays covered: the null-argument branches, the
 * self-position branch and unscaledScreenPos's screen-anchor path (the root
 * case of the accumulation loop, whose parent check is null-safe).
 */
class ViewGeomTest {

    /** Inert View subclass: overrides only the NON-final accessor the helpers
     *  read (the screen anchor); everything else stays at the stub defaults
     *  via testOptions.unitTests.isReturnDefaultValues. */
    private class FakeView(
        private val anchorX: Int = 0,
        private val anchorY: Int = 0,
    ) : View(null) {
        override fun getLocationOnScreen(outLocation: IntArray) {
            outLocation[0] = anchorX
            outLocation[1] = anchorY
        }
    }

    @Test
    fun positionInRejectsNullArguments() {
        val a = FakeView()
        val out = IntArray(2)
        assertFalse(ViewGeom.positionIn(null, a, out))
        assertFalse(ViewGeom.positionIn(a, null, out))
    }

    @Test
    fun positionInOfTheAncestorItselfIsItsOwnOrigin() {
        // the walk loop is skipped when v === ancestor: origin, true
        val a = FakeView()
        val out = IntArray(2)
        assertTrue(ViewGeom.positionIn(a, a, out))
        assertEquals(0, out[0])
        assertEquals(0, out[1])
    }

    @Test
    fun cumulativeScaleOfNullIsNeutral() {
        assertEquals(1f, ViewGeom.cumulativeScale(null), 0f)
    }

    @Test
    fun unscaledScreenPosAnchorsAtGetLocationOnScreen() {
        // single-view tree: the parent check ('cur.parent is View') is
        // null-safe, so the loop is skipped and the helper anchors at
        // getLocationOnScreen -- the root case of the accumulation loop.
        val root = FakeView(anchorX = -7, anchorY = 42)
        val out = IntArray(2)
        assertTrue(ViewGeom.unscaledScreenPos(root, out))
        assertEquals(-7, out[0])
        assertEquals(42, out[1])
    }

    @Test
    fun unscaledScreenPosRoundsTheAnchorSumWithoutDrift() {
        // Math.round(anchor + 0): the root case rounds without drift
        val root = FakeView(anchorX = 100, anchorY = 200)
        val out = IntArray(2)
        assertTrue(ViewGeom.unscaledScreenPos(root, out))
        assertEquals(100, out[0])
        assertEquals(200, out[1])
    }
}
