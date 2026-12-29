package io.github.a23bc.liquidglass

import android.graphics.Canvas
import android.graphics.RecordingCanvas
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import java.lang.reflect.Method

/**
 * Paints the host's pages into a glass capture.
 *
 * <p>Both panels sample the pages under the pill whenever they re-record. They
 * used to do it with {@code page.draw(canvas)}, which runs the page's own
 * drawing code again on top of the pass that has just drawn it, and that code
 * is the host's. WeChat's is the case in point: since 8.0.72 every page is a
 * {@code FrostedContentView}, whose {@code dispatchDraw} records all of its
 * children into an intermediate {@code RenderNode} of its own before drawing
 * that (8.0.78). Drawing the page again re-records that node, and a node with a
 * new display list is damaged over its whole bounds — the whole page, i.e. the
 * whole screen — so every re-capture of a pill-sized strip turned into a
 * full-screen redraw.
 *
 * <p>None of it has to run again. The pill is drawn after the pager, so by the
 * time a panel records, every page already holds this frame's display list, and
 * {@code ViewGroup.drawChild} on a hardware canvas hands that list over instead
 * of drawing the child anew. It is protected, hence the reflection; should it
 * ever be out of reach the pages are redrawn as before.
 */
class Backdrop private constructor() {

    companion object {

        /**
         * Draws the pages of {@code pager} that are on screen, with the screen
         * point ({@code left}, {@code top}) at the canvas origin and everything
         * beyond {@code width} x {@code height} from there clipped away.
         */
        @JvmStatic
        fun draw(c: RecordingCanvas, pager: ViewGroup, night: Boolean,
                 left: Int, top: Int, width: Int, height: Int) {
            // Lay down the page colour first. Any part of the capture the pages do
            // not cover — which happens as soon as WeChat slides the bar past the
            // bottom of the content — is otherwise never drawn, and transparent
            // black turns into solid black once it goes through the blur.
            c.drawColor(if (night) 0xFF111111.toInt() else 0xFFF7F7F7.toInt())
            val drawChild = drawChild()
            var recorded = false
            var sawPage = false
            if (drawChild != null) {
                try {
                    sawPage = drawRecorded(c, pager, drawChild, left, top, width, height)
                    recorded = true
                } catch (t: Throwable) {
                    // Not retried: a reflective call that fails once will again.
                    sDrawChild = null
                    LiquidGlassModule.logErr("recorded page capture failed, redrawing pages", t)
                }
            }
            if (!recorded) {
                sawPage = drawRedrawn(c, pager, left, top, width, height)
            }
            if (!sawPage) {
                drawPager(c, pager, left, top)
            }
        }
    }
}

private var sDrawChild: Method? = null
private var sDrawChildResolved = false

/** Scratch; every caller is on the UI thread. */
private val sPos = IntArray(2)
private val sVisible = Rect()
/** drawChild's arguments, reused so a capture allocates nothing. */
private val sArgs = arrayOfNulls<Any>(3)

/**
 * Draws each page from the display list the pager's own pass recorded.
 *
 * @return whether the pager has a visible page at all, drawn or culled
 */
private fun drawRecorded(c: Canvas, pager: ViewGroup, drawChild: Method,
                         left: Int, top: Int, width: Int, height: Int): Boolean {
    // The pages sit in the pager's content space, which its own display
    // list shifts by the scroll before drawing them. That one shift puts
    // every page where it is on screen; drawChild adds each page's own
    // position and transform from its render node.
    ViewGeom.unscaledScreenPos(pager, sPos)
    val ox = (sPos[0] - pager.scrollX - left).toFloat()
    val oy = (sPos[1] - pager.scrollY - top).toFloat()
    // The capture's bounds, in that same content space.
    val cl = -ox
    val ct = -oy
    val cr = cl + width
    val cb = ct + height
    val args = sArgs
    args[0] = c
    args[2] = pager.drawingTime
    var sawPage = false
    val save = c.save()
    try {
        c.translate(ox, oy)
        c.clipRect(cl, ct, cr, cb)
        for (i in 0 until pager.childCount) {
            val page = pager.getChildAt(i)
            if (page.visibility != View.VISIBLE) {
                continue
            }
            sawPage = true
            val pl = page.left + page.translationX
            val pt = page.top + page.translationY
            if (pl >= cr || pt >= cb
                    || pl + page.width <= cl || pt + page.height <= ct) {
                continue // nowhere near the pill
            }
            if (page.animation != null) {
                // drawChild steps a legacy Animation as it draws, and the
                // pager's own pass has already stepped it for this frame.
                val s = c.save()
                c.translate(pl, pt)
                page.draw(c)
                c.restoreToCount(s)
            } else {
                args[1] = page
                drawChild.invoke(pager, *args)
            }
        }
    } finally {
        c.restoreToCount(save)
        // Held statically; must not keep the canvas or a page alive.
        args[0] = null
        args[1] = null
        args[2] = null
    }
    return sawPage
}

/**
 * Draws each page by running its draw again, placed by its own screen
 * position. Drawing only the "current" page leaves the other half of the
 * bar with nothing to refract mid-swipe — it renders black.
 */
private fun drawRedrawn(c: Canvas, pager: ViewGroup,
                        left: Int, top: Int, width: Int, height: Int): Boolean {
    var drewAny = false
    for (i in 0 until pager.childCount) {
        val page = pager.getChildAt(i)
        if (page.visibility != View.VISIBLE
                || !page.getGlobalVisibleRect(sVisible) || sVisible.isEmpty()) {
            continue
        }
        page.getLocationOnScreen(sPos)
        val dx = (sPos[0] - left).toFloat()
        val dy = (sPos[1] - top).toFloat()
        val save = c.save()
        c.translate(dx, dy)
        // Clip after translating, i.e. in the page's own coordinates, so
        // ViewGroup can reject non-intersecting children early. Clipping
        // before the translate would reject everything.
        c.clipRect(-dx, -dy, -dx + width, -dy + height)
        page.draw(c)
        c.restoreToCount(save)
        drewAny = true
    }
    return drewAny
}

/** Last resort when no page is on screen: the pager as a whole. */
private fun drawPager(c: Canvas, pager: ViewGroup, left: Int, top: Int) {
    pager.getLocationOnScreen(sPos)
    val save = c.save()
    c.translate((sPos[0] - left).toFloat(), (sPos[1] - top).toFloat())
    pager.draw(c)
    c.restoreToCount(save)
}

private fun drawChild(): Method? {
    if (!sDrawChildResolved) {
        sDrawChildResolved = true
        try {
            val m = ViewGroup::class.java.getDeclaredMethod("drawChild",
                    Canvas::class.java, View::class.java, Long::class.java)
            m.isAccessible = true
            sDrawChild = m
        } catch (t: Throwable) {
            LiquidGlassModule.logErr(
                    "ViewGroup.drawChild out of reach, pages are redrawn", t)
        }
    }
    return sDrawChild
}

/**
 * Draws [child] into [c] at its layout position, handing over [parent]'s
 * recorded display list when it is current — the same ViewGroup.drawChild
 * trick [draw] uses for pages. Falls back to the child's own drawing code,
 * placed at its layout position, when the reflective path is out of reach.
 * Used by the hidden lens source replay (GlasmioOverlay.drawNativeTabReplay).
 */
internal fun drawChildInto(c: Canvas, parent: ViewGroup, child: View) {
    val drawChild = drawChild()
    if (drawChild != null) {
        try {
            drawChild.invoke(parent, c, child, parent.drawingTime)
            return
        } catch (t: Throwable) {
            // Not retried: a reflective call that fails once will again.
            sDrawChild = null
            LiquidGlassModule.logErr("recorded tab capture failed, redrawing tab", t)
        }
    }
    val save = c.save()
    c.translate(child.left + child.translationX, child.top + child.translationY)
    child.draw(c)
    c.restoreToCount(save)
}
