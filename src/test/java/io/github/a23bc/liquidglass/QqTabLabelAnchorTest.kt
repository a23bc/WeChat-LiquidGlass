package io.github.a23bc.liquidglass

import android.widget.RelativeLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QqTabLabelAnchor's layout-parameter arithmetic -- the JVM-testable
 * subset. The view-walking callers in LiquidGlassInstaller need a live
 * view tree and are verified on device; what stays covered here is the
 * conversion core: bottom-anchor detection, the rule conversion, the
 * stale-depth re-pin after a density change, the host-revert re-pin, and
 * the snapshot round trip.
 *
 * The platform stub's rule methods do nothing, so the fake below owns
 * the rule array the production code reads and writes; the margins are
 * plain public fields on the stub hierarchy.
 */
class QqTabLabelAnchorTest {

    private class FakeLabelParams : RelativeLayout.LayoutParams(0, 0) {
        val fakeRules = IntArray(24)
        override fun addRule(rule: Int) {
            fakeRules[rule] = RelativeLayout.TRUE
        }
        override fun addRule(rule: Int, anchor: Int) {
            fakeRules[rule] = anchor
        }
        override fun removeRule(rule: Int) {
            fakeRules[rule] = 0
        }
        override fun getRule(rule: Int): Int = fakeRules[rule]
        override fun getRules(): IntArray = fakeRules
    }

    @Test
    fun anchorDepthIsADpFigureAcrossDensities() {
        assertEquals(115, QqTabLabelAnchor.anchorPx(3.6f))
        assertEquals(96, QqTabLabelAnchor.anchorPx(3.0f))
        assertEquals(84, QqTabLabelAnchor.anchorPx(2.625f))
        assertEquals(128, QqTabLabelAnchor.anchorPx(4.0f))
    }

    @Test
    fun bottomAnchoredByRuleConvertsToPinnedTop() {
        val lp = FakeLabelParams()
        lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
        lp.bottomMargin = 22
        assertTrue(QqTabLabelAnchor.isBottomAnchored(lp))
        assertTrue(QqTabLabelAnchor.convertToTopAnchor(lp, 115))
        assertEquals(RelativeLayout.TRUE, lp.getRule(RelativeLayout.ALIGN_PARENT_TOP))
        assertEquals(0, lp.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM))
        assertEquals(115, lp.topMargin)
        assertEquals(0, lp.bottomMargin)
    }

    @Test
    fun convertedLabelConvergesAndCostsNoFurtherChange() {
        val lp = FakeLabelParams()
        lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
        lp.bottomMargin = 22
        assertTrue(QqTabLabelAnchor.convertToTopAnchor(lp, 115))
        assertFalse(QqTabLabelAnchor.convertToTopAnchor(lp, 115))
        assertEquals(115, lp.topMargin)
    }

    @Test
    fun foreignAnchorsAreLeftAlone() {
        val centered = FakeLabelParams()
        centered.addRule(RelativeLayout.CENTER_VERTICAL)
        assertFalse(QqTabLabelAnchor.isBottomAnchored(centered))
        assertFalse(QqTabLabelAnchor.convertToTopAnchor(centered, 115))
        assertEquals(0, centered.getRule(RelativeLayout.ALIGN_PARENT_TOP))

        val topAnchored = FakeLabelParams()
        topAnchored.addRule(RelativeLayout.ALIGN_PARENT_TOP)
        topAnchored.topMargin = 40
        assertFalse(QqTabLabelAnchor.isBottomAnchored(topAnchored))

        val plain = FakeLabelParams()
        assertFalse(QqTabLabelAnchor.isBottomAnchored(plain))
        assertFalse(QqTabLabelAnchor.convertToTopAnchor(plain, 115))
        assertEquals(0, plain.getRule(RelativeLayout.ALIGN_PARENT_TOP))
    }

    @Test
    fun staleDepthAfterDensityChangeRePins() {
        val lp = FakeLabelParams()
        lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
        lp.bottomMargin = 22
        assertTrue(QqTabLabelAnchor.convertToTopAnchor(lp, 115))
        assertTrue(QqTabLabelAnchor.convertToTopAnchor(lp, 96))
        assertEquals(96, lp.topMargin)
        assertEquals(RelativeLayout.TRUE, lp.getRule(RelativeLayout.ALIGN_PARENT_TOP))
        assertEquals(0, lp.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM))
    }

    @Test
    fun revertedBottomAnchorIsRePinnedOnTheNextPass() {
        val lp = FakeLabelParams()
        lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
        lp.bottomMargin = 22
        assertTrue(QqTabLabelAnchor.convertToTopAnchor(lp, 115))
        // The host rewrites its own layout: back to bottom-anchored.
        lp.removeRule(RelativeLayout.ALIGN_PARENT_TOP)
        lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
        lp.topMargin = 0
        lp.bottomMargin = 22
        assertTrue(QqTabLabelAnchor.convertToTopAnchor(lp, 115))
        assertEquals(115, lp.topMargin)
        assertEquals(0, lp.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM))
    }

    @Test
    fun snapshotRestoreRoundTripReturnsTheHostAnchorExactly() {
        val native = FakeLabelParams()
        native.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
        native.addRule(RelativeLayout.CENTER_HORIZONTAL)
        native.addRule(RelativeLayout.BELOW, 12345)
        native.topMargin = 0
        native.bottomMargin = 22
        val snapshot = QqTabLabelAnchor.Snapshot(native)
        assertTrue(QqTabLabelAnchor.convertToTopAnchor(native, 115))
        snapshot.restore(native)
        assertEquals(0, native.topMargin)
        assertEquals(22, native.bottomMargin)
        assertEquals(RelativeLayout.TRUE,
                native.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM))
        assertEquals(RelativeLayout.TRUE,
                native.getRule(RelativeLayout.CENTER_HORIZONTAL))
        assertEquals(12345, native.getRule(RelativeLayout.BELOW))
        assertEquals(0, native.getRule(RelativeLayout.ALIGN_PARENT_TOP))
    }
}
