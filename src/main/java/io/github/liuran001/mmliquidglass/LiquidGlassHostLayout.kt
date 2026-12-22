package io.github.liuran001.mmliquidglass

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

class LiquidGlassHostLayout(
    context: Context,
    sampleRoot: ViewGroup,
    bar: ViewGroup,
) : FrameLayout(context) {

    private val mSampleRoot: ViewGroup
    private var mDarkMode: Boolean

    /**
     * Re-reads dark/light so theme switches follow the app live. Asked on every
     * frame, run at most every 300ms and once more after the frames stop: a
     * theme switch redraws the screen for only a handful of frames.
     */
    private val mThemeProbe = ClockThrottle(300L) { probeTheme() }
    private var mThemeProbed = false

    /**
     * The Glasmio overlay this host feeds. Set once the renderer attaches;
     * theme changes are pushed into its dark/light state.
     */
    private var mOverlayState: GlasmioOverlayState? = null

    /**
     * Reserves the drop-shadow band.
     *
     * <p>The shadow itself is Glasmio's now: the pill's drop shadow rides the
     * pill view, so it slides and fades with the bar. The padding stays
     * because {@code setElevation} draws nothing in this view tree whatever
     * WeChat does to it — the band is the room the glass shadow draws into.
     *
     * <p>The host reserves {@link #mShadowPad} of padding on every side;
     * children (MATCH_PARENT) shrink into the inner box the glass fills.
     */
    private var mShadowPad = 0

    /**
     * Optional gesture owner. It gets first refusal on every touch, but is
     * expected to claim only drags so WeChat's own tab views keep their taps.
     */
    interface DragHandler {
        fun onIntercept(ev: android.view.MotionEvent): Boolean
        fun onTouch(ev: android.view.MotionEvent): Boolean
    }

    private var mDragHandler: DragHandler? = null
    private val mTouchSlop: Int
    private var mGestureDownX = 0f
    private var mGestureDownY = 0f
    private var mAncestorsBlocked = false

    private var mPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null

    /** The app's own bar, kept so the theme can be re-read off its labels. */
    private var mBar: ViewGroup

    init {
        mSampleRoot = sampleRoot
        mBar = bar
        mTouchSlop = android.view.ViewConfiguration.get(context).getScaledTouchSlop()
        val detected = detectDarkFromText(bar)
        mDarkMode = resolveDark(context, detected)
        setTag(GLASS_TAG)
        LiquidGlassModule.log(android.util.Log.INFO,
                "host created: sdk=" + Build.VERSION.SDK_INT
                        + " dark=" + mDarkMode + " source=" + darkSource(detected)
                        + " uiMode=" + isSystemNight(context)
                        + " textProbe=" + detected)
    }

    fun setOverlayState(state: GlasmioOverlayState) {
        mOverlayState = state
        // Initialise from the already-resolved theme rather than waiting for
        // a transition that may never occur.
        state.dark.value = mDarkMode
    }

    fun setupShadow(density: Float) {
        mShadowPad = (density * 14f).roundToInt()
        setPadding(mShadowPad, mShadowPad, mShadowPad, mShadowPad)
    }

    fun shadowPad(): Int {
        return mShadowPad
    }

    fun setDragHandler(handler: DragHandler) {
        mDragHandler = handler
    }

    /**
     * Keeps an outer drawer or pager from claiming a drag that began on the
     * floating bar.
     *
     * <p>Call the parent directly instead of {@link #requestDisallowInterceptTouchEvent}:
     * setting the flag on this ViewGroup as well would prevent our own
     * {@link #onInterceptTouchEvent} from seeing the MOVE that starts a droplet
     * drag. Taps still go to the app's tab children. Horizontal movement stays
     * protected for the droplet, while a clearly vertical gesture is released
     * after QQ's own tab widget has had enough travel to fire its native
     * swipe-up callback.
     */
    private fun protectGestureFromAncestors(ev: android.view.MotionEvent) {
        val action = ev.actionMasked
        val parent = parent
        if (parent == null) {
            return
        }
        if (action == android.view.MotionEvent.ACTION_DOWN) {
            mGestureDownX = ev.x
            mGestureDownY = ev.y
            mAncestorsBlocked = true
            parent.requestDisallowInterceptTouchEvent(true)
            return
        }
        if (action == android.view.MotionEvent.ACTION_MOVE && mAncestorsBlocked) {
            val dx = ev.x - mGestureDownX
            val dy = ev.y - mGestureDownY
            // QQTabWidget's native upward action fires after 50 px. Releasing
            // before that would let the outer drawer cancel the child first.
            val verticalRelease = max(mTouchSlop.toFloat(), 50f)
            if (abs(dy) > verticalRelease && abs(dy) > abs(dx)) {
                mAncestorsBlocked = false
                parent.requestDisallowInterceptTouchEvent(false)
            }
            return
        }
        if ((action == android.view.MotionEvent.ACTION_UP
                || action == android.view.MotionEvent.ACTION_CANCEL)
                && mAncestorsBlocked) {
            mAncestorsBlocked = false
            parent.requestDisallowInterceptTouchEvent(false)
        }
    }

    /** True when the event point lies on the glass surface itself. */
    private fun onGlassSurface(ev: android.view.MotionEvent): Boolean {
        val pad = shadowPad()
        return ev.x >= pad && ev.x <= getWidth() - pad
                && ev.y >= pad && ev.y <= getHeight() - pad
    }

    override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (LiquidGlassInstaller.isBarHidden()) {
            // Bar left the screen in the app's own exit: stay out of touches
            // so the surface underneath (mini-program page) gets them.
            return false
        }
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN && !onGlassSurface(ev)) {
            // The down point is on the shadow padding or beside the capsule --
            // outside the glass surface, where the host app's own content (the
            // fold band row hugging the pill top) may live. Pressing an
            // invisible bar there reads as a ghost reaction; let the event
            // fall through to the view beneath instead.
            return false
        }
        protectGestureFromAncestors(ev)
        try {
            val handler = mDragHandler
            if (handler != null && handler.onIntercept(ev)) {
                return true
            }
        } catch (t: Throwable) {
            LiquidGlassModule.logErr("drag intercept failed", t)
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (LiquidGlassInstaller.isBarHidden()) {
            return false
        }
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN && !onGlassSurface(ev)) {
            // See onInterceptTouchEvent: downs outside the glass surface pass
            // through instead of pressing the bar.
            return false
        }
        protectGestureFromAncestors(ev)
        try {
            val handler = mDragHandler
            if (handler != null && handler.onTouch(ev)) {
                return true
            }
        } catch (t: Throwable) {
            LiquidGlassModule.logErr("drag touch failed", t)
        }
        return super.onTouchEvent(ev)
    }

    fun attach() {
        detach()
        // The pre-draw hook only feeds the throttled theme probe now; the
        // Glasmio layers re-record their backdrops from their own draw
        // listeners (GlasmioOverlay.attachStaleWatch).
        mPreDrawListener = ViewTreeObserver.OnPreDrawListener {
            if (isAttachedToWindow
                    && visibility == VISIBLE
                    && width > 0 && height > 0) {
                mThemeProbe.request()
            }
            true
        }
        mSampleRoot.viewTreeObserver.addOnPreDrawListener(mPreDrawListener)
        playRevealAnimation()
    }

    fun detach() {
        val listener = mPreDrawListener
        if (listener != null) {
            mSampleRoot.viewTreeObserver.removeOnPreDrawListener(listener)
            mPreDrawListener = null
        }
        mThemeProbe.cancel()
    }

    override fun onDetachedFromWindow() {
        detach()
        super.onDetachedFromWindow()
    }

    /** Reads dark/light through the same signal {@link #resolveDark} picked at install. */
    private fun probeTheme() {
        // Only walk the labels for the apps that are decided by them; for the
        // rest this stays the config read it always was.
        val app = LiquidGlassModule.app()
        val probe = if (app != null && app.preferTextColorProbe) detectDarkFromText(mBar) else null
        val detected = resolveDark(context, probe)
        if (!mThemeProbed) {
            mThemeProbed = true
            LiquidGlassModule.log(android.util.Log.INFO,
                    "theme probe first sample: dark=" + detected
                            + " current=" + mDarkMode)
        }
        if (detected != mDarkMode) {
            mDarkMode = detected
            val overlay = mOverlayState
            if (overlay != null) {
                overlay.dark.value = mDarkMode
            }
            LiquidGlassModule.log(android.util.Log.INFO,
                    "theme switched: dark=" + mDarkMode)
        }
    }

    /* ---------------- liquid motion ---------------- */

    private fun playRevealAnimation() {
        try {
            pivotX = width * 0.5f
            pivotY = height.toFloat()
            scaleY = 0.86f
            alpha = 0f
            animate().alpha(1f).scaleY(1f)
                    .setDuration(380L)
                    .setInterpolator(OvershootInterpolator(1.1f))
                    .withEndAction {
                        // The press puff (DropletDragController) scales this view
                        // around its centre; restore the centre pivot the reveal
                        // animation moved to the bottom edge.
                        pivotX = width * 0.5f
                        pivotY = height * 0.5f
                    }
                    .start()
        } catch (ignored: Throwable) {
        }
    }

    companion object {
        val GLASS_TAG: Any = Any()
    }
}

/**
 * Light or dark, from whichever signal the host app actually honours.
 *
 * <p>WeChat's uiMode is the whole story — it resolves day/night through
 * standard {@code values-night} qualifiers — so the label probe there is
 * logged and nothing more. QQ's skin engine has a night mode independent of
 * the system's, and the labels are the only thing that reflects it, so the
 * probe leads and uiMode is the fallback for when it finds no labels.
 */
private fun resolveDark(context: Context, textProbe: Boolean?): Boolean {
    val app = LiquidGlassModule.app()
    if (app != null && app.preferTextColorProbe && textProbe != null) {
        return textProbe
    }
    return isSystemNight(context)
}

private fun darkSource(textProbe: Boolean?): String {
    val app = LiquidGlassModule.app()
    return if (app != null && app.preferTextColorProbe && textProbe != null)
        "text-color" else "uiMode"
}

private fun isSystemNight(context: Context): Boolean {
    val mode = context.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK
    return mode == Configuration.UI_MODE_NIGHT_YES
}

/**
 * Follows the app's actual rendering: bright nav text means a dark bar.
 *
 * <p>WeChat nests each tab label three levels deep, and the same subtree also
 * holds the unread-count badge (white on red) which would poison a
 * first-match probe. Taking the most common colour across all labels sidesteps
 * that: three of the four tabs always carry the unselected colour, so the
 * badge and the single selected label can never win the vote.
 */
private fun detectDarkFromText(bar: ViewGroup?): Boolean? {
    if (bar == null) {
        return null
    }
    try {
        val votes = java.util.HashMap<Int, Int>()
        collectTextColors(bar, votes)
        var best = 0
        var bestCount = 0
        for (e in votes.entries) {
            if (e.value > bestCount) {
                bestCount = e.value
                best = e.key
            }
        }
        if (bestCount == 0) {
            return null
        }
        val lum = (0.299f * Color.red(best)
                + 0.587f * Color.green(best)
                + 0.114f * Color.blue(best)) / 255f
        return lum > 0.5f
    } catch (ignored: Throwable) {
    }
    return null
}

private fun collectTextColors(v: View, votes: MutableMap<Int, Int>) {
    if (v.visibility != View.VISIBLE) {
        return
    }
    if (v is android.widget.TextView) {
        // Badges carry a background drawable; plain labels do not.
        if (v.background == null && v.text != null
                && v.text.length > 0) {
            val csl = v.textColors
            if (csl != null) {
                val col = csl.defaultColor or 0xFF000000.toInt()
                val prev = votes.get(col)
                votes.put(col, if (prev == null) 1 else prev + 1)
            }
        }
        return
    }
    if (v is ViewGroup) {
        for (i in 0 until v.childCount) {
            collectTextColors(v.getChildAt(i), votes)
        }
    }
}
