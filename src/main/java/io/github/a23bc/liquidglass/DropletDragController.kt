package io.github.a23bc.liquidglass

import android.view.Choreographer
import androidx.compose.animation.core.EaseOut
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import java.lang.ref.WeakReference
import io.github.neoruaa.glasmio.glass.LiquidMenuSpring
import io.github.neoruaa.glasmio.glass.LiquidMenuSpringSpec
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Press/drag behaviour for the droplet: a port of Glasmio's internal
 * {@code NavigationTabMotion} (glasmio-ui) onto this module's Choreographer
 * frame loop.
 *
 * <p>All motion primitives are Glasmio's: {@link LiquidMenuSpring} closed-form
 * damped oscillators for centre/width/lift/puff/flex; the NavigationTabMotion
 * spring specs (NavigationTabMotion.kt:336-345: TrackingCenter .85/.20,
 * BottomRestingCenter .85/.40, BottomTrackingWidth .85/.30, RestingWidth
 * .85/.60, LensLift 1/.25, MinimumLiftSeconds .22); the platter puff springs
 * (GlassBottomBar.kt:698-715); and the acceleration-driven loupe flex
 * (IosLoupeMotion.kt:352-388 — ported verbatim below because {@code loupeFlex}
 * is internal to glasmio-ui).
 *
 * <p>The host View carries the single spec puff (navigationPressScale over the
 * puff spring); this class writes the droplet translation, the lift (press)
 * progress, the flex scale factors and the flex drift into
 * {@link GlasmioOverlayState}.
 *
 * <p>Taps still belong to WeChat — the gesture is only claimed once the finger
 * has moved horizontally past the touch slop.
 */
class DropletDragController(
    state: GlasmioOverlayState,
    host: View,
    tabRow: ViewGroup?,
    droplet: View,
    bar: View?,
    density: Float,
) : LiquidGlassHostLayout.DragHandler {

    private val mState = state
    private val mHostRef = WeakReference(host)
    private var mTabRowRef: WeakReference<ViewGroup?> = WeakReference(tabRow)
    /** The lens view and the app's bar. During a press the two trade the
     *  host's topmost child slot so the lens' opaque capsule covers the bar's
     *  1f glyphs (the demo's indicator z-order, GlassBottomBar.kt:1168-1188). */
    private val mDropletRef: WeakReference<View> = WeakReference(droplet)
    private val mBarRef: WeakReference<View?> = WeakReference(bar)
    private val mTouchSlop = ViewConfiguration.get(host.context).getScaledTouchSlop()
    private val mDensity = density

    // NavigationTabMotion.kt:47-52.
    private val mCenter = LiquidMenuSpring(0.05f * density, 0.5f * density)
    private val mWidth = LiquidMenuSpring(0.05f * density, 0.5f * density)
    private val mLift = LiquidMenuSpring(0.001f, 0.015f)
    private val mPuff = LiquidMenuSpring(0.001f, 0.015f)
    private val mHorizontalFlex = LiquidMenuSpring(0.001f, 0.015f)
    private val mVerticalFlex = LiquidMenuSpring(0.001f, 0.015f)
    private val mFlexDrift = LiquidMenuSpring(0.05f * density, 0.5f * density)

    private var mTargetCenter = 0f
    private var mTracking = false
    private var mDragFingerStartX = 0f
    private var mDragStartY = 0f
    /** GlassBottomBar.kt:565 touchAnchor: finger offset from the lens centre,
     *  as a fraction of the touched tab's width, clamped to +/-0.5. */
    private var mDragAnchor = 0f
    private var mDragStartRowX = 0f
    /** GlassBottomBar.kt:536 offsetAnimation: the bar rides the finger during
     *  a lens drag (snapTo displacement) and settles back to 0 on release. */
    private val mPlatterOffset = LiquidMenuSpring(0.5f, 2f)

    private var mDragging = false
    // Finger-down on the bar without drag slop yet: the finger still owns the
    // lens (press glides it to the pressed tab), so a host-side selection flip
    // landing inside that window must not yank it back to the selected tab.
    private var mFingerDown = false
    private var mReleasePending = false
    private var mReleaseWasRequested = false
    private var mLiftedFor = 0f

    private var mLastFrameNs = 0L
    private var mFrameScheduled = false

    /** Flex low-pass series, in dp (NavigationTabMotion.kt:62-66). */
    private var mFilteredPosition = 0f
    private var mFilteredVelocity = 0f
    private var mFilteredAcceleration = 0f
    private var mMovementPending = false

    /** Loupe flex spec, re-derived from the live size fraction (:295-307). */
    private var mFlexSizeFraction = -1f
    private var mFlexMinScale = 0f
    private var mFlexMaxScale = 0f
    private var mFlexScalePoints = 0f
    private var mFlexNormalization = 0f
    private lateinit var mTrackingFlexSpec: LiquidMenuSpringSpec
    private lateinit var mRestingFlexSpec: LiquidMenuSpringSpec

    /** Scratch for {@link ViewGeom#positionIn}; every use is on the UI thread. */
    private val mPos = IntArray(2)

    private var mStillFrames = 0
    private var mRestFrames = 0

    init {
        mHorizontalFlex.reset(1f)
        mVerticalFlex.reset(1f)
        applyFlexSpec(0f)
    }

    /** Re-derives the loupe flex spec from the size fraction (:295-307). */
    private fun applyFlexSpec(sizeFraction: Float) {
        mFlexSizeFraction = sizeFraction
        mFlexMinScale = lerpT(0.90f, 0.75f, sizeFraction)
        mFlexMaxScale = lerpT(1.10f, 1.15f, sizeFraction)
        mFlexScalePoints = lerpT(10f, 100f, sizeFraction)
        mFlexNormalization = lerpT(2000f, 2500f, sizeFraction)
        val response = lerpT(0.444f, 0.50f, sizeFraction)
        mTrackingFlexSpec = LiquidMenuSpringSpec(lerpT(0.56f, 0.90f, sizeFraction), response)
        mRestingFlexSpec = LiquidMenuSpringSpec(lerpT(0.56f, 1f, sizeFraction), response)
    }

    /** Platter puff spring specs, from the flex spring progress (GlassBottomBar.kt:698-707). */
    private fun retargetPuff(pressed: Boolean) {
        val barWc = mState.barWidth.value
        val platterLength = max(barWc / mDensity, 58f)
        val progress = if (platterLength < 120f) 0f
                else clamp((platterLength - 44f) / 116f, 0f, 1f)
        if (pressed) {
            val response = 0.262f + (0.314f - 0.262f) * progress
            mPuff.target(1f, LiquidMenuSpringSpec(0.625f, response))
        } else {
            val response = 0.4f + (0.36f - 0.4f) * progress
            mPuff.target(0f, LiquidMenuSpringSpec(lerpT(0.375f, 0.6f, progress), response))
        }
    }

    /**
     * Rebinds to the row the app currently owns. Cancelling any in-flight
     * gesture keeps a half-finished spring from continuing against the old
     * geometry; the selection watcher snaps to the current tab after the new
     * row lays out.
     */
    fun setTabRow(tabRow: ViewGroup?) {
        mTabRowRef = WeakReference(tabRow)
        mDragging = false
        mFingerDown = false
        mReleasePending = false
        mReleaseWasRequested = false
        mLiftedFor = 0f
        mLastFrameNs = 0L
        val row = tabRow
        if (row != null && rawTabCount(row) > 0) {
            val first = centerOf(tabAt(row, 0))
            val last = centerOf(tabAt(row, tabCount(row) - 1))
            mCenter.reset(clamp(mCenter.value, first, last))
            mTargetCenter = mCenter.value
            mWidth.reset(widthOf(tabAt(row, selectedIndex(row))))
        }
        mLift.reset(0f)
        resetFlex()
        publish()
    }

    /* ---------------- external drive ---------------- */

    /**
     * The selection changed — the only thing allowed to move the droplet other
     * than a finger. Ignored mid-drag so a mid-gesture page switch cannot yank
     * the droplet out from under the finger.
     */
    fun animateToIndex(index: Int, immediate: Boolean) {
        if (!immediate && (mDragging || mFingerDown)) {
            // The finger owns the lens from press until release; a selection
            // flip landing inside that window (the host's selection can lag a
            // tap by hundreds of ms) is left for the commit path after release.
            // The hard geometry snap (immediate) bypasses the gate, mirroring
            // GlassBottomBar.kt:617-619 where snapTo is not isDragging-gated.
            return
        }
        val row = mTabRowRef.get()
        if (row == null || rawTabCount(row) == 0) {
            return
        }
        val target = clampIndex(row, index)
        val center = centerOf(tabAt(row, target))
        val width = widthOf(tabAt(row, target))
        // Releasing a drag already aimed the spring here, and the resulting
        // performClick() bounces the selection straight back at us.
        if (!immediate && abs(mTargetCenter - center) < 0.01f) {
            return
        }
        if (immediate) {
            mCenter.reset(center)
            mWidth.reset(width)
            mTargetCenter = center
            mTracking = false
            mLift.reset(0f)
            mPuff.reset(0f)
            mReleasePending = false
            mReleaseWasRequested = false
            resetFlex()
            publish()
            return
        }
        press()
        moveTo(center, width, false)
        release()
    }

    /* ---------------- gestures ---------------- */

    override fun onIntercept(ev: MotionEvent): Boolean {
        return when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mDragFingerStartX = ev.x
                mDragStartY = ev.y
                mDragging = false
                mFingerDown = true
                // Glasmio gives the bar immediate press feedback on touch-down
                // anywhere on the bar (not only over the lens); the lens lift
                // and the bar puff share this press.
                if (mState.dropletVisible.value) {
                    press()
                    // NavigationTabMotion.kt:105-108 + GlassBottomBar.kt:558-566:
                    // down anchors the finger (touchAnchor, clamped +/-0.5 of the
                    // tab width) and glides the lens to the pressed tab on the
                    // resting spring — the lens moves before any drag starts.
                    val row = mTabRowRef.get()
                    if (row != null && tabCount(row) > 0) {
                        val rowX = fingerRowX(ev)
                        mDragStartRowX = rowX
                        val pressed = indexAt(row, rowX)
                        val center = centerOf(tabAt(row, pressed))
                        val width = widthOf(tabAt(row, pressed))
                        mDragAnchor = clamp((rowX - center) / width, -0.5f, 0.5f)
                        moveTo(center, width, false)
                    }
                    schedule()
                }
                false
            }
            MotionEvent.ACTION_MOVE -> {
                if (mDragging) {
                    return true
                }
                if (!mState.dropletVisible.value) {
                    return false
                }
                val dx = ev.x - mDragFingerStartX
                val dy = ev.y - mDragStartY
                if (abs(dx) > mTouchSlop && abs(dx) > abs(dy)) {
                    // NavigationTabMotion.kt:105-108 fires onDragStarted at down,
                    // not at slop; the per-event onDrag math lives in onTouch.
                    mDragging = true
                    schedule()
                    true
                } else {
                    false
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mFingerDown = false
                release()
                false
            }
            else -> {
                false
            }
        }
    }

    override fun onTouch(ev: MotionEvent): Boolean {
        val row = mTabRowRef.get()
        if (!mDragging || row == null || rawTabCount(row) == 0) {
            return false
        }
        return when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                // GlassBottomBar.kt:588-597 onDrag: centre = finger - anchor*tab
                // width (the grabbed column, re-derived per event), tracking
                // spring; the platter snaps to displacement = finger - down.
                val rowX = fingerRowX(ev)
                val pressed = indexAt(row, rowX)
                val width = widthOf(tabAt(row, pressed))
                val first = centerOf(tabAt(row, 0))
                val last = centerOf(tabAt(row, tabCount(row) - 1))
                val center = clamp(rowX - mDragAnchor * width, first, last)
                moveTo(center, width, true)
                mPlatterOffset.reset(rowX - mDragStartRowX)
                schedule()
                true
            }
            MotionEvent.ACTION_UP -> {
                // GlassBottomBar.kt:568-581 onDragStopped: the target is the tab
                // under the release point (not the lagging spring centre), on the
                // resting spring; the platter settles back to zero.
                val index = indexAt(row, fingerRowX(ev))
                moveTo(centerOf(tabAt(row, index)), widthOf(tabAt(row, index)), false)
                mDragging = false
                // Mirrored from onIntercept: after the host claims the MOVE the
                // terminal events can arrive through this path instead, and a
                // leaked finger flag would gate post-release programmatic
                // switches until the next DOWN->UP cycle.
                mFingerDown = false
                release()
                mPlatterOffset.target(0f, PLATTER_SETTLE)
                val tab = tabAt(row, index)
                if (tab != null && !tab.isSelected) {
                    tab.performClick()
                }
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                // NavigationTabMotion.kt:152-157 cancelDrag: return to the
                // selected tab and settle; no click is committed.
                val sel = selectedIndex(row)
                moveTo(centerOf(tabAt(row, sel)), widthOf(tabAt(row, sel)), false)
                mDragging = false
                mFingerDown = false
                release()
                mPlatterOffset.target(0f, PLATTER_SETTLE)
                true
            }
            else -> {
                true
            }
        }
    }

    /* ---------------- press / release ---------------- */

    private fun press() {
        // NavigationTabMotion.press (:206): a new press cancels a pending release.
        mReleasePending = false
        if (!mReleaseWasRequested) {
            mLiftedFor = 0f
        }
        mReleaseWasRequested = true
        mLift.target(1f, LENS_LIFT)
        retargetPuff(true)
        // Scope the press window's z-order to the lens: the demo keeps the
        // indicator topmost so its opaque capsule covers the 1f glyphs below
        // (GlassBottomBar.kt:1168-1188); see liftLensOverBar.
        liftLensOverBar()
        schedule()
    }

    private fun release() {
        if (!mReleaseWasRequested) {
            return
        }
        mReleasePending = true
        schedule()
    }

    /* ---------------- lens z-order ---------------- */

    /**
     * Moves the lens above the app's bar in the host's child order for the
     * press window. The demo paints the indicator last (GlassBottomBar.kt:
     * 1168-1188), so inside the capsule its opaque face hides the 1f glyphs
     * below and the lifted copy is the only selected content on screen; this
     * port keeps the bar topmost at rest, so the swap is scoped to the press.
     * A lens already holding the top slot is left alone.
     */
    private fun liftLensOverBar() {
        val host = mHostRef.get() as? ViewGroup ?: return
        val droplet = mDropletRef.get() ?: return
        if (host.childCount == 0
                || host.getChildAt(host.childCount - 1) === droplet) {
            return
        }
        host.bringChildToFront(droplet)
    }

    /**
     * Puts the app's bar back on top once the lift has settled to rest. The
     * lens' own resting copy then realigns with the native glyphs
     * (NativeControlLens.kt:930-935), so the swap is seam-free. Driven by the
     * lift state rather than a latch, and verified against the live child
     * order: a structure refresh or a hard reset that cancels the press
     * mid-window still returns the bar to the top slot.
     */
    private fun restoreBarZOrder() {
        if (mReleaseWasRequested || mLift.value > LENS_REST_LIFT) {
            return
        }
        val host = mHostRef.get() as? ViewGroup ?: return
        val droplet = mDropletRef.get() ?: return
        val bar = mBarRef.get() ?: return
        if (host.childCount == 0
                || host.getChildAt(host.childCount - 1) !== droplet) {
            return
        }
        host.bringChildToFront(bar)
    }

    /* ---------------- frame loop ---------------- */

    private fun schedule() {
        if (mFrameScheduled) {
            return
        }
        mFrameScheduled = true
        mLastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(Choreographer.FrameCallback { onFrame(it) })
    }

    private fun needsFrame(): Boolean {
        return !mCenter.isSettled || !mWidth.isSettled || !mLift.isSettled
                || !mPuff.isSettled || mReleasePending
                || (mReleaseWasRequested && mLiftedFor < MINIMUM_LIFT_SECONDS)
                || mMovementPending || !mHorizontalFlex.isSettled
                || !mVerticalFlex.isSettled || !mFlexDrift.isSettled
                || !mPlatterOffset.isSettled
    }

    private fun onFrame(frameNs: Long) {
        mFrameScheduled = false
        val dt = if (mLastFrameNs == 0L) 1f / 60f else (frameNs - mLastFrameNs) / 1e9f
        mLastFrameNs = frameNs
        advance(dt)
        if (needsFrame() || mReleasePending || mDragging) {
            mFrameScheduled = true
            Choreographer.getInstance().postFrameCallback(Choreographer.FrameCallback { onFrame(it) })
        }
    }

    /** NavigationTabMotion.advance (:258-278). */
    private fun advance(seconds: Float) {
        if (seconds <= 0f) {
            return
        }
        val dt = min(seconds, 0.1f)
        val positionWasMoving = !mCenter.isSettled
        mCenter.advance(dt)
        mWidth.advance(dt)
        mLift.advance(dt)
        mPuff.advance(dt)
        if (mReleaseWasRequested) {
            mLiftedFor = min(mLiftedFor + dt, MINIMUM_LIFT_SECONDS)
        }
        if (mReleasePending && mLiftedFor >= MINIMUM_LIFT_SECONDS
                && abs(mCenter.value - mTargetCenter) <= 8f * mDensity) {
            mReleasePending = false
            mReleaseWasRequested = false
            mLift.target(0f, LENS_LIFT)
            retargetPuff(false)
        }
        if (positionWasMoving || mMovementPending) {
            updateFlex(dt, positionWasMoving)
        }
        mHorizontalFlex.advance(dt)
        mVerticalFlex.advance(dt)
        mFlexDrift.advance(dt)
        publish()
    }

    /** NavigationTabMotion.updateFlex (:282-316), with the ported loupeFlex. */
    private fun updateFlex(dt: Float, positionWasMoving: Boolean) {
        // Self-heal: a poisoned low-pass series must not stick. The spec's
        // series tracks the live centre; re-seed it whenever it goes non-finite.
        if (!mFilteredPosition.isFinite() || !mFilteredVelocity.isFinite()
                || !mFilteredAcceleration.isFinite()) {
            sLoggedFlexNaN = true
            resetFlex()
        }
        val position = mCenter.value / mDensity
        val alpha = loupeLowPassAlpha(0.3f, dt)
        val nextPosition = lerpT(mFilteredPosition, position, alpha)
        val nextVelocity = lerpT(mFilteredVelocity, (nextPosition - mFilteredPosition) / dt, alpha)
        val acceleration = (abs(nextVelocity) - abs(mFilteredVelocity)) / dt
        mFilteredAcceleration = lerpT(mFilteredAcceleration, acceleration, alpha)
        mFilteredPosition = nextPosition
        mFilteredVelocity = nextVelocity
        mMovementPending = positionWasMoving || abs(mFilteredPosition - position) > 0.01f
                || abs(mFilteredVelocity) > 0.1f || abs(mFilteredAcceleration) > 2f
        // Rest latch: once the centre has been still and the series has quieted
        // down (loose bounds), pin movementPending false so the flex springs
        // ease to the resting identity instead of ringing on a decaying tail
        // (the visible idle twitch after a tab switch).
        val stillLoose = !positionWasMoving
                && abs(mFilteredPosition - position) <= 0.1f
                && abs(mFilteredVelocity) <= 1.0f
                && abs(mFilteredAcceleration) <= 10f
        mRestFrames = if (stillLoose) mRestFrames + 1 else 0
        if (mRestFrames >= 10) {
            mMovementPending = false
        }
        val liveWidth = max(mWidth.value / mDensity + 16f * mLift.value, 1f)
        val liveHeight = mState.dropletHeight.value / mDensity + 16f * mLift.value
        val sizeFraction = clamp((min(liveWidth, liveHeight) - 37f) / 33f, 0f, 1f)
        if (sizeFraction != mFlexSizeFraction) {
            applyFlexSpec(sizeFraction)
        }
        val spring = if (mTracking) mTrackingFlexSpec else mRestingFlexSpec
        val flex = if (mMovementPending)
            loupeFlex(mFilteredAcceleration, mFilteredVelocity, liveWidth, liveHeight)
        else floatArrayOf(1f, 1f, 0f)
        // Envelope clamp: the loupe soft-clamp saturates near +/-30% of the
        // resting body; a misbehaving series must never push the lens past
        // that envelope (observed sx=0.5/sy=1.68 stretched the lens idle).
        flex[0] = clampFinite(flex[0], FLEX_MIN, FLEX_MAX)
        flex[1] = clampFinite(flex[1], FLEX_MIN, FLEX_MAX)
        flex[2] = clampFinite(flex[2], -liveWidth * 0.25f, liveWidth * 0.25f)
        // Hard rest: once the centre has been still for ~half a second the
        // flex springs return to the resting identity instead of lingering
        // on a perturbed target.
        val still = !positionWasMoving && abs(mFilteredPosition - position) <= 0.01f
                && abs(mFilteredVelocity) <= 0.1f && abs(mFilteredAcceleration) <= 2f
        mStillFrames = if (still) mStillFrames + 1 else 0
        if (mStillFrames > 30) {
            mStillFrames = 0
            resetFlex()
        }
        if (sLoggedFlexNaN && !sFlexNaNLoggedOnce) {
            sFlexNaNLoggedOnce = true
            LiquidGlassModule.logErr("flex low-pass was non-finite; re-seeded", null)
        }
        mHorizontalFlex.target(flex[0], spring)
        mVerticalFlex.target(flex[1], spring)
        mFlexDrift.target(flex[2] * mDensity, spring)
    }

    private fun resetFlex() {
        // The re-seed source must itself be finite: a poisoned centre would
        // re-contaminate the low-pass series on the very next frame.
        if (!mCenter.value.isFinite()) {
            mCenter.reset(mTargetCenter)
        }
        mFilteredPosition = mCenter.value / mDensity
        mFilteredVelocity = 0f
        mFilteredAcceleration = 0f
        mMovementPending = false
        mHorizontalFlex.reset(1f)
        mVerticalFlex.reset(1f)
        mFlexDrift.reset(0f)
    }

    private fun moveTo(center: Float, width: Float, tracking: Boolean) {
        mTargetCenter = center
        mTracking = tracking
        mCenter.target(center, if (tracking) TRACKING_CENTER else BOTTOM_RESTING_CENTER)
        mWidth.target(width, if (tracking) BOTTOM_TRACKING_WIDTH else RESTING_WIDTH)
        schedule()
    }

    /* ---------------- publish ---------------- */

    private fun publish() {
        // The lens z-slot follows the lift state; checking on every publish
        // also covers the rebind and hard-reset paths, which cancel the press
        // and republish without running a frame.
        restoreBarZOrder()
        val row = mTabRowRef.get()
        if (row == null || tabCount(row) == 0) {
            return
        }
        val dropletW = mState.dropletWidth.value
        if (dropletW <= 0f) {
            return
        }
        val host = mHostRef.get()
        if (host == null) {
            return
        }
        val baseX: Float
        if (ViewGeom.positionIn(row, host, mPos)) {
            baseX = (mPos[0] - host.paddingLeft).toFloat()
        } else {
            baseX = (row.left - host.paddingLeft).toFloat()
        }
        // Finite guards: a non-finite value here would reach Compose sizes
        // (roundToInt throws on NaN) and take the host app down with it.
        val tx = baseX + mCenter.value - dropletW / 2f
        if (tx.isFinite()) {
            mState.dropletTranslationX.value = tx
        } else {
            logNonFinite("translationX", tx)
        }
        val lift = mLift.value
        if (lift.isFinite()) {
            mState.pressProgress.value = lift
        } else {
            logNonFinite("pressProgress", lift)
        }
        setFinite(mState.dropletScaleX, mHorizontalFlex.value, "scaleX")
        setFinite(mState.dropletScaleY, mVerticalFlex.value, "scaleY")
        setFinite(mState.flexOffsetX, mFlexDrift.value, "flexOffsetX")
        // One spec puff on the whole host (NavigationIndicatorGeometry.kt:35-36,
        // 14.55dp expansion for the 58dp bar), driven by the platter puff
        // spring: glass, droplet and the app's tabs ride along together.
        val puff = mPuff.value
        val barLift = BAR_LIFT_DP * mDensity
        val barScale = 1f + barLift * puff / max(1f, mState.barWidth.value)
        if (barScale.isFinite()) {
            host.scaleX = barScale
            host.scaleY = barScale
        } else {
            logNonFinite("barScale", barScale)
        }
        // GlassBottomBar.kt:681-683: the platter does NOT ride the finger 1:1;
        // the raw offset is normalized by the bar width, clamped to +/-1, and
        // mapped through the 4dp content inset with an EaseOut curve -- the bar
        // only nudges slightly while the lens drags, settling back to 0.
        val ox = mPlatterOffset.value
        val fraction = clamp(ox / max(1f, mState.barWidth.value), -1f, 1f)
        // fraction.sign: the ease term vanishes at 0, so the zero case may take
        // either side without changing the result.
        val sign = if (fraction >= 0f) 1f else -1f
        val platterTx = PLATTER_FOLLOW_DP * mDensity * sign * EaseOut.transform(abs(fraction))
        if (platterTx.isFinite()) {
            host.translationX = platterTx
        } else {
            logNonFinite("platterOffsetX", platterTx)
        }
    }

    /* ---------------- geometry ---------------- */

    private fun fingerRowX(ev: MotionEvent): Float {
        val row = mTabRowRef.get()
        val host = mHostRef.get()
        if (row == null || host == null || !ViewGeom.positionIn(row, host, mPos)) {
            return mCenter.value
        }
        return ev.x - mPos[0]
    }

    private fun selectedIndex(row: ViewGroup): Int {
        for (i in 0 until row.childCount) {
            val tab = row.getChildAt(i)
            if (tab.isSelected) {
                return i
            }
        }
        return 0
    }

    private fun indexAt(row: ViewGroup, rowX: Float): Int {
        // The span scan moved verbatim into bandIndexAt() below (pure, unit-
        // testable); the row is flattened into parallel left/width arrays first.
        val n = row.childCount
        val lefts = FloatArray(n)
        val widths = FloatArray(n)
        for (i in 0 until n) {
            val tab = row.getChildAt(i)
            lefts[i] = tab.left.toFloat()
            widths[i] = tab.width.toFloat()
        }
        return bandIndexAt(lefts, widths, rowX)
    }

    private fun nearestIndex(row: ViewGroup, center: Float): Int {
        var best = 0
        var bestDistance = Float.MAX_VALUE
        for (i in 0 until row.childCount) {
            val distance = abs(centerOf(row.getChildAt(i)) - center)
            if (distance < bestDistance) {
                bestDistance = distance
                best = i
            }
        }
        return best
    }

    /* ---------------- ported loupe flex (IosLoupeMotion.kt) ---------------- */

    private fun flexLowerBound(dimension: Float): Float {
        return max(mFlexMinScale, (dimension - mFlexScalePoints) / dimension)
    }

    private fun flexUpperBound(dimension: Float): Float {
        return min(mFlexMaxScale, (dimension + mFlexScalePoints) / dimension)
    }

    /**
     * IosLoupeMotion.kt:352-388 loupeFlex, x-axis only (the tab bar drags
     * horizontally, NavigationTabMotion passes Offset(acceleration, 0)).
     * Returns {scaleX, scaleY, driftX}.
     */
    private fun loupeFlex(acceleration: Float, velocity: Float, width: Float, height: Float): FloatArray {
        if (acceleration == 0f) {
            return floatArrayOf(1f, 1f, 0f)
        }
        val nx = acceleration / mFlexNormalization
        var scaleX = 1f
        var scaleY = 1f
        var driftX = 0f
        val widthLower = flexLowerBound(width)
        val widthUpper = flexUpperBound(width)
        val stretch = loupeSoftClamp(lerp(nx, 1f, widthUpper), widthLower, widthUpper)
        scaleX += stretch - 1f
        val heightLower = flexLowerBound(height)
        val heightUpper = flexUpperBound(height)
        val squeeze = loupeSoftClamp(lerp(nx, 1f, heightLower), heightLower, heightUpper)
        scaleY += squeeze - 1f
        driftX = (1f - stretch) * 0.5f * width * Math.signum(velocity)
        return floatArrayOf(scaleX, scaleY, driftX)
    }

    companion object {
        /** Glasmio bar press puff lift, in dp (the 58dp-bar expansion of GlassBottomBar.kt:304-323). */
        private val BAR_LIFT_DP = 14.55f
        /** GlassBottomBar.kt:164/511/683: the drag-follow magnitude is the
         *  content inset (4dp), eased -- not the raw finger displacement. */
        private val PLATTER_FOLLOW_DP = 4f
        /** GlassBottomBar.kt:548 settlePlatter spring(1f, 300f, 0.5f): damping 1,
         *  stiffness 300 -> omega = sqrt(300), response = 2*pi/omega ~= 0.363s. */
        private val PLATTER_SETTLE = LiquidMenuSpringSpec(1f, 0.363f)

        // NavigationTabMotion.kt:336-345.
        private val TRACKING_CENTER = LiquidMenuSpringSpec(0.85f, 0.20f)
        private val BOTTOM_RESTING_CENTER = LiquidMenuSpringSpec(0.85f, 0.40f)
        private val BOTTOM_TRACKING_WIDTH = LiquidMenuSpringSpec(0.85f, 0.30f)
        private val RESTING_WIDTH = LiquidMenuSpringSpec(0.85f, 0.60f)
        private val LENS_LIFT = LiquidMenuSpringSpec(1f, 0.25f)
        /** NavigationTabMotion.kt:337: UIKit hang time is a minimum lifted lifetime. */
        private val MINIMUM_LIFT_SECONDS = 0.22f

        /** Lift at or below which the lens reads as at rest: its resting copy
         *  realigns with the native glyphs, so the bar can reclaim the top
         *  z-slot without a seam. Mirrors the lift spring's settle tolerance
         *  (LiquidMenuSpring valueTolerance of mLift). */
        private val LENS_REST_LIFT = 0.001f

        /** One-shot diagnostics for the flex low-pass self-heal. */
        private var sLoggedFlexNaN = false
        private var sFlexNaNLoggedOnce = false

        /** Loupe envelope: soft-clamp asymptotes of GlasmioLoupeFlexMotion's
         *  resting bounds (.75/.9 min, 1.10/1.15 max, IosLoupeMotion.kt:303-308). */
        private val FLEX_MIN = 0.6f
        private val FLEX_MAX = 1.3f
    }
}

// IosLoupeMotion.kt:26-29, 301.
private val REFERENCE_FRAME_SECONDS = 1f / 60f
private val MAX_FRAME_SECONDS = 0.1f
private val SOFT_CLAMP_SLOPE = 0.55f

private fun tabCount(row: ViewGroup?): Int {
    return max(1, TabBarBridge.tabCount(row))
}

/** Raw count; 0 means the row is empty or gone — callers must bail out. */
private fun rawTabCount(row: ViewGroup?): Int {
    return if (row == null) 0 else TabBarBridge.tabCount(row)
}

private fun tabAt(row: ViewGroup?, index: Int): View? {
    return TabBarBridge.tabAt(row, index)
}

internal fun centerOf(tab: View?): Float {
    return if (tab == null) 0f else tab.left + tab.width / 2f
}

internal fun widthOf(tab: View?): Float {
    return if (tab == null) 0f else tab.width.toFloat()
}

private fun clampIndex(row: ViewGroup?, index: Int): Int {
    return max(0, min(index, TabBarBridge.tabCount(row) - 1))
}

internal fun loupeLowPassAlpha(alphaPerFrame: Float, elapsedSeconds: Float): Float {
    val frame = clamp(elapsedSeconds, 0f, MAX_FRAME_SECONDS) / REFERENCE_FRAME_SECONDS
    return 1f - Math.pow((1f - alphaPerFrame).toDouble(), frame.toDouble()).toFloat()
}

/** IosLoupeMotion.kt:298 loupeLerp(amount, from, to) semantics. */
internal fun lerp(amount: Float, from: Float, to: Float): Float {
    return (1f - amount) * from + amount * to
}

/** Kotlin/Compose lerp(start, stop, fraction) semantics, used where the
 *  spec sources (NavigationTabMotion.kt:285-288, :299-306, GlassBottomBar.kt:705)
 *  interpolate with the fraction last. Keeping both helpers explicit avoids
 *  transcribing the two spec lerp orders into one. */
internal fun lerpT(from: Float, to: Float, fraction: Float): Float {
    return from + (to - from) * fraction
}

internal fun loupeSoftClamp(value: Float, lower: Float, upper: Float): Float {
    val margin = (upper - lower) / 3f
    if (margin <= 0f) {
        return clamp(value, lower, upper)
    }
    if (value > upper) {
        return upper + margin * Math.tanh(((value - upper) / margin * SOFT_CLAMP_SLOPE).toDouble()).toFloat()
    }
    if (value < lower) {
        val floor = lower - margin
        return floor + margin * (Math.tanh(((value - floor) / margin * SOFT_CLAMP_SLOPE
                - SOFT_CLAMP_SLOPE).toDouble()).toFloat() + 1f)
    }
    return value
}

private var sLoggedNonFinite = false

private fun setFinite(state: androidx.compose.runtime.MutableFloatState, value: Float, tag: String) {
    if (value.isFinite()) {
        state.value = value
    } else {
        logNonFinite(tag, value)
    }
}

private fun logNonFinite(tag: String, value: Float) {
    if (!sLoggedNonFinite) {
        sLoggedNonFinite = true
        LiquidGlassModule.logErr("non-finite motion value " + tag + " = " + value, null)
    }
}

internal fun clamp(v: Float, lo: Float, hi: Float): Float {
    return if (v < lo) lo else if (v > hi) hi else v
}

/** NaN-safe clamp: a non-finite value falls back to the neutral 1. */
internal fun clampFinite(v: Float, lo: Float, hi: Float): Float {
    return if (v.isFinite()) clamp(v, lo, hi) else 1f
}

/** Pure band lookup extracted from indexAt (GlassBottomBar.kt:588-597 onDrag):
 *  the first tab whose [left, left+width) span contains rowX wins; past the last
 *  edge it clamps to the last tab (empty row keeps the old childCount-1 = -1
 *  sentinel). Deliberately no magnetic snap to tab centres -- the drag is
 *  band-semantic. Covered by DropletMathTest. */
internal fun bandIndexAt(lefts: FloatArray, widths: FloatArray, rowX: Float): Int {
    for (i in lefts.indices) {
        if (rowX < lefts[i] + widths[i]) {
            return i
        }
    }
    return lefts.size - 1
}
