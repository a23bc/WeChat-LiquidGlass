package io.github.a23bc.liquidglass

import android.widget.RelativeLayout
import kotlin.math.roundToInt

/**
 * QQ's tab-label vertical anchoring as pure layout-parameter arithmetic --
 * no view tree, no layout pass -- so the conversion runs on the JVM in unit
 * tests exactly as it runs on the device.
 *
 * <p>QQ lays each tab column out as a fixed-height RelativeLayout with two
 * independent anchors: the icon is drawn 5dp below the column top and is
 * 29dp tall -- the same figures the icon-only centring shift is derived
 * from -- while the label is held to the column bottom by a margin of about
 * 6dp. The icon-label distance is therefore the leftover slack between the
 * two anchors, and it grows by exactly as much as the label height shrinks.
 * That is what a smaller label font triggers: the bottom anchor holds, the
 * label sinks, and the gap widens.
 *
 * <p>This pass turns the label into a top-anchored member of a contiguous
 * stack instead: its top is pinned a fixed depth below the column top, the
 * icon stays where the host draws it, and every pixel the label does not
 * need falls below the label. The icon-label distance then no longer depends
 * on the label height at all, on any device and at any font scale.
 *
 * <p>The pinned depth is {@link #LABEL_TOP_DP}. Every quantity that
 * contributes to it is a dp/sp figure of QQ's own layout, so it holds
 * across densities: the native bottom anchor sits 6dp above a 54dp column
 * bottom, and at the stock label height (about 16dp) that leaves the label
 * top at 54 - 6 - 16 = 32dp -- about 3dp under the icon glyph's ink, which
 * lands near 29dp from the column top. Pinning there reproduces the native
 * spacing at the spec label size instead of re-deriving it per font.
 *
 * <p>The conversion works purely on rules and margins. RelativeLayout
 * places its children by rule, and its LayoutParams carries no gravity of
 * its own -- gravity lives on the layout groups that read it, FrameLayout's
 * and LinearLayout's -- so there is nothing vertical to preserve beyond the
 * rule set and the two margins. Anything the host anchors other than the
 * bottom rule is left exactly as it is.
 */
class QqTabLabelAnchor private constructor() {

    /**
     * The label's vertical-anchor state before the conversion: enough to
     * put the host's own layout back exactly.
     */
    class Snapshot private constructor(
            private val topMargin: Int,
            private val bottomMargin: Int,
            private val rules: IntArray) {

        constructor(lp: RelativeLayout.LayoutParams) : this(
                lp.topMargin, lp.bottomMargin, lp.getRules().clone())

        /** Restores the host's own vertical anchor on {@code lp}. */
        fun restore(lp: RelativeLayout.LayoutParams) {
            lp.topMargin = topMargin
            lp.bottomMargin = bottomMargin
            lp.removeRule(RelativeLayout.ALIGN_PARENT_TOP)
            for (i in rules.indices) {
                if (rules[i] != 0) {
                    lp.addRule(i, rules[i])
                }
            }
        }
    }

    companion object {

        /** Fixed depth of the label top below the column top, in dp. */
        const val LABEL_TOP_DP = 32f

        /** The label top depth in px for this density. */
        fun anchorPx(density: Float): Int = (LABEL_TOP_DP * density).roundToInt()

        /**
         * Whether the label is held to the column bottom by rule -- the
         * only anchoring this pass understands and converts.
         */
        fun isBottomAnchored(lp: RelativeLayout.LayoutParams): Boolean {
            return lp.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM) != 0
        }

        /**
         * Pins the label top to {@code anchorPx} below the column top.
         *
         * <p>A label this pass already converted keeps its top-anchor form
         * across density changes: a stale margin is re-pinned rather than
         * left behind. The caller gates this on labels the pass owns (the
         * view tag) or has just recognised as bottom-anchored, so a label
         * the host anchors any other way never reaches the conversion.
         *
         * @return true when the parameters changed and the caller must
         * request a layout; false when the label already sits at the anchor
         * or holds an anchoring this pass does not touch.
         */
        fun convertToTopAnchor(lp: RelativeLayout.LayoutParams, anchorPx: Int): Boolean {
            val hasTopRule = lp.getRule(RelativeLayout.ALIGN_PARENT_TOP) != 0
            val hasBottomRule = lp.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM) != 0
            if (hasTopRule && !hasBottomRule) {
                // Top-anchor form: converged at this depth, or a density
                // change left the margin stale.
                if (lp.topMargin == anchorPx && lp.bottomMargin == 0) {
                    return false
                }
                lp.topMargin = anchorPx
                lp.bottomMargin = 0
                return true
            }
            if (!isBottomAnchored(lp)) {
                // An anchoring this pass does not understand: leave it alone.
                return false
            }
            lp.addRule(RelativeLayout.ALIGN_PARENT_TOP)
            lp.removeRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
            lp.removeRule(RelativeLayout.CENTER_VERTICAL)
            lp.topMargin = anchorPx
            lp.bottomMargin = 0
            return true
        }
    }
}
