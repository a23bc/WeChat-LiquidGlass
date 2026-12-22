package io.github.liuran001.mmliquidglass;

import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

import java.lang.ref.WeakReference;

import io.github.neoruaa.glasmio.glass.LiquidMenuSpring;
import io.github.neoruaa.glasmio.glass.LiquidMenuSpringSpec;

/**
 * Press/drag behaviour for the droplet: a port of Glasmio's internal
 * {@code NavigationTabMotion} (glasmio-ui) onto this module's Choreographer
 * frame loop, replacing the former KernelSU {@code DampedDragAnimation} port.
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
final class DropletDragController implements LiquidGlassHostLayout.DragHandler {

    /** Glasmio bar press puff lift, in dp (the 58dp-bar expansion of GlassBottomBar.kt:304-323). */
    private static final float BAR_LIFT_DP = 14.55f;

    // NavigationTabMotion.kt:336-345.
    private static final LiquidMenuSpringSpec TRACKING_CENTER =
            new LiquidMenuSpringSpec(.85f, .20f);
    private static final LiquidMenuSpringSpec BOTTOM_RESTING_CENTER =
            new LiquidMenuSpringSpec(.85f, .40f);
    private static final LiquidMenuSpringSpec BOTTOM_TRACKING_WIDTH =
            new LiquidMenuSpringSpec(.85f, .30f);
    private static final LiquidMenuSpringSpec RESTING_WIDTH =
            new LiquidMenuSpringSpec(.85f, .60f);
    private static final LiquidMenuSpringSpec LENS_LIFT =
            new LiquidMenuSpringSpec(1f, .25f);
    /** NavigationTabMotion.kt:337: UIKit hang time is a minimum lifted lifetime. */
    private static final float MINIMUM_LIFT_SECONDS = .22f;

    // IosLoupeMotion.kt:26-29, 301.
    private static final float REFERENCE_FRAME_SECONDS = 1f / 60f;
    private static final float MAX_FRAME_SECONDS = 0.1f;
    private static final float SOFT_CLAMP_SLOPE = 0.55f;

    private final GlasmioOverlayState mState;
    private final WeakReference<View> mHostRef;
    private WeakReference<ViewGroup> mTabRowRef;
    private final int mTouchSlop;
    private final float mDensity;

    // NavigationTabMotion.kt:47-52.
    private final LiquidMenuSpring mCenter;
    private final LiquidMenuSpring mWidth;
    private final LiquidMenuSpring mLift;
    private final LiquidMenuSpring mPuff;
    private final LiquidMenuSpring mHorizontalFlex;
    private final LiquidMenuSpring mVerticalFlex;
    private final LiquidMenuSpring mFlexDrift;

    private float mTargetCenter;
    private boolean mTracking;
    private float mDragFingerStartX;
    private float mDragStartY;
    private float mDragCenterStart;
    private float mDragWidth;

    private boolean mDragging;
    private boolean mReleasePending;
    private boolean mReleaseWasRequested;
    private float mLiftedFor;

    private long mLastFrameNs;
    private boolean mFrameScheduled;

    /** Flex low-pass series, in dp (NavigationTabMotion.kt:62-66). */
    private float mFilteredPosition;
    private float mFilteredVelocity;
    private float mFilteredAcceleration;
    private boolean mMovementPending;

    /** Loupe flex spec, re-derived from the live size fraction (:295-307). */
    private float mFlexSizeFraction = -1f;
    private float mFlexMinScale;
    private float mFlexMaxScale;
    private float mFlexScalePoints;
    private float mFlexNormalization;
    private LiquidMenuSpringSpec mTrackingFlexSpec;
    private LiquidMenuSpringSpec mRestingFlexSpec;

    /** Scratch for {@link ViewGeom#positionIn}; every use is on the UI thread. */
    private final int[] mPos = new int[2];

    /** One-shot diagnostics for the flex low-pass self-heal. */
    private static boolean sLoggedFlexNaN = false;
    private static boolean sFlexNaNLoggedOnce = false;
    private int mStillFrames = 0;
    private int mRestFrames = 0;
    /** Loupe envelope: soft-clamp asymptotes of GlasmioLoupeFlexMotion's
     *  resting bounds (.75/.9 min, 1.10/1.15 max, IosLoupeMotion.kt:303-308). */
    private static final float FLEX_MIN = 0.6f;
    private static final float FLEX_MAX = 1.3f;

    DropletDragController(GlasmioOverlayState state, View host,
                          ViewGroup tabRow, float density) {
        mState = state;
        mHostRef = new WeakReference<>(host);
        mTabRowRef = new WeakReference<>(tabRow);
        mTouchSlop = ViewConfiguration.get(host.getContext()).getScaledTouchSlop();
        mDensity = density;

        mCenter = new LiquidMenuSpring(.05f * density, .5f * density);
        mWidth = new LiquidMenuSpring(.05f * density, .5f * density);
        mLift = new LiquidMenuSpring(.001f, .015f);
        mPuff = new LiquidMenuSpring(.001f, .015f);
        mHorizontalFlex = new LiquidMenuSpring(.001f, .015f);
        mVerticalFlex = new LiquidMenuSpring(.001f, .015f);
        mFlexDrift = new LiquidMenuSpring(.05f * density, .5f * density);
        mHorizontalFlex.reset(1f);
        mVerticalFlex.reset(1f);
        applyFlexSpec(0f);
    }

    /** Re-derives the loupe flex spec from the size fraction (:295-307). */
    private void applyFlexSpec(float sizeFraction) {
        mFlexSizeFraction = sizeFraction;
        mFlexMinScale = lerpT(.90f, .75f, sizeFraction);
        mFlexMaxScale = lerpT(1.10f, 1.15f, sizeFraction);
        mFlexScalePoints = lerpT(10f, 100f, sizeFraction);
        mFlexNormalization = lerpT(2000f, 2500f, sizeFraction);
        float response = lerpT(.444f, .50f, sizeFraction);
        mTrackingFlexSpec = new LiquidMenuSpringSpec(lerpT(.56f, .90f, sizeFraction), response);
        mRestingFlexSpec = new LiquidMenuSpringSpec(lerpT(.56f, 1f, sizeFraction), response);
    }

    /** Platter puff spring specs, from the flex spring progress (GlassBottomBar.kt:698-707). */
    private void retargetPuff(boolean pressed) {
        float barWc = mState.barWidth.getValue();
        float platterLength = Math.max(barWc / mDensity, 58f);
        float progress = platterLength < 120f ? 0f
                : clamp((platterLength - 44f) / 116f, 0f, 1f);
        if (pressed) {
            float response = .262f + (.314f - .262f) * progress;
            mPuff.target(1f, new LiquidMenuSpringSpec(.625f, response));
        } else {
            float response = .4f + (.36f - .4f) * progress;
            mPuff.target(0f, new LiquidMenuSpringSpec(lerpT(.375f, .6f, progress), response));
        }
    }

    /**
     * Rebinds to the row the app currently owns. Cancelling any in-flight
     * gesture keeps a half-finished spring from continuing against the old
     * geometry; the selection watcher snaps to the current tab after the new
     * row lays out.
     */
    void setTabRow(ViewGroup tabRow) {
        mTabRowRef = new WeakReference<>(tabRow);
        mDragging = false;
        mReleasePending = false;
        mReleaseWasRequested = false;
        mLiftedFor = 0f;
        mLastFrameNs = 0L;
        ViewGroup row = tabRow;
        if (row != null && rawTabCount(row) > 0) {
            float first = centerOf(tabAt(row, 0));
            float last = centerOf(tabAt(row, tabCount(row) - 1));
            mCenter.reset(clamp(mCenter.getValue(), first, last));
            mTargetCenter = mCenter.getValue();
            mWidth.reset(widthOf(tabAt(row, selectedIndex(row))));
        }
        mLift.reset(0f);
        mReleaseWasRequested = false;
        resetFlex();
        publish();
    }

    /* ---------------- external drive ---------------- */

    /**
     * The selection changed — the only thing allowed to move the droplet other
     * than a finger. Ignored mid-drag so a mid-gesture page switch cannot yank
     * the droplet out from under the finger.
     */
    void animateToIndex(int index, boolean immediate) {
        if (mDragging) {
            return;
        }
        ViewGroup row = mTabRowRef.get();
        if (row == null || rawTabCount(row) == 0) {
            return;
        }
        int target = clampIndex(row, index);
        float center = centerOf(tabAt(row, target));
        float width = widthOf(tabAt(row, target));
        // Releasing a drag already aimed the spring here, and the resulting
        // performClick() bounces the selection straight back at us.
        if (!immediate && Math.abs(mTargetCenter - center) < 0.01f) {
            return;
        }
        if (immediate) {
            mCenter.reset(center);
            mWidth.reset(width);
            mTargetCenter = center;
            mTracking = false;
            mLift.reset(0f);
            mPuff.reset(0f);
            mReleasePending = false;
            mReleaseWasRequested = false;
            resetFlex();
            publish();
            return;
        }
        press();
        moveTo(center, width, false);
        release();
    }

    /* ---------------- gestures ---------------- */

    @Override
    public boolean onIntercept(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                mDragFingerStartX = ev.getX();
                mDragStartY = ev.getY();
                mDragging = false;
                // Glasmio gives the bar immediate press feedback on touch-down
                // anywhere on the bar (not only over the lens); the lens lift
                // and the bar puff share this press.
                if (mState.dropletVisible.getValue()) {
                    press();
                    schedule();
                }
                return false;
            }
            case MotionEvent.ACTION_MOVE: {
                if (mDragging) {
                    return true;
                }
                if (!mState.dropletVisible.getValue()) {
                    return false;
                }
                float dx = ev.getX() - mDragFingerStartX;
                float dy = ev.getY() - mDragStartY;
                if (Math.abs(dx) > mTouchSlop && Math.abs(dx) > Math.abs(dy)) {
                    mDragging = true;
                    // NavigationTabMotion onDragStarted: press, then move to the
                    // pressed tab in tracking mode.
                    press();
                    ViewGroup row = mTabRowRef.get();
                    if (row != null && tabCount(row) > 0) {
                        int pressed = indexAt(row, fingerRowX(ev));
                        mDragCenterStart = centerOf(tabAt(row, pressed));
                        mDragWidth = widthOf(tabAt(row, pressed));
                        moveTo(mDragCenterStart, mDragWidth, true);
                    }
                    schedule();
                    return true;
                }
                return false;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                release();
                return false;
            default:
                return false;
        }
    }

    @Override
    public boolean onTouch(MotionEvent ev) {
        ViewGroup row = mTabRowRef.get();
        if (!mDragging || row == null || rawTabCount(row) == 0) {
            return false;
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_MOVE: {
                float first = centerOf(tabAt(row, 0));
                float last = centerOf(tabAt(row, tabCount(row) - 1));
                float target = clamp(fingerRowX(ev), first, last);
                moveTo(target, mDragWidth, true);
                schedule();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                int index = nearestIndex(row, mCenter.getValue());
                moveTo(centerOf(tabAt(row, index)), widthOf(tabAt(row, index)), false);
                mDragging = false;
                release();
                View tab = tabAt(row, index);
                if (tab != null && !tab.isSelected()) {
                    tab.performClick();
                }
                return true;
            }
            default:
                return true;
        }
    }

    /* ---------------- press / release ---------------- */

    private void press() {
        // NavigationTabMotion.press (:206): a new press cancels a pending release.
        mReleasePending = false;
        if (!mReleaseWasRequested) {
            mLiftedFor = 0f;
        }
        mReleaseWasRequested = true;
        mLift.target(1f, LENS_LIFT);
        retargetPuff(true);
        schedule();
    }

    private void release() {
        if (!mReleaseWasRequested) {
            return;
        }
        mReleasePending = true;
        schedule();
    }

    /* ---------------- frame loop ---------------- */

    private void schedule() {
        if (mFrameScheduled) {
            return;
        }
        mFrameScheduled = true;
        mLastFrameNs = 0L;
        Choreographer.getInstance().postFrameCallback(this::onFrame);
    }

    private boolean needsFrame() {
        return !mCenter.isSettled() || !mWidth.isSettled() || !mLift.isSettled()
                || !mPuff.isSettled() || mReleasePending
                || (mReleaseWasRequested && mLiftedFor < MINIMUM_LIFT_SECONDS)
                || mMovementPending || !mHorizontalFlex.isSettled()
                || !mVerticalFlex.isSettled() || !mFlexDrift.isSettled();
    }

    private void onFrame(long frameNs) {
        mFrameScheduled = false;
        float dt = mLastFrameNs == 0L ? 1f / 60f : (frameNs - mLastFrameNs) / 1e9f;
        mLastFrameNs = frameNs;
        advance(dt);
        if (needsFrame() || mReleasePending || mDragging) {
            mFrameScheduled = true;
            Choreographer.getInstance().postFrameCallback(this::onFrame);
        }
    }

    /** NavigationTabMotion.advance (:258-278). */
    private void advance(float seconds) {
        if (seconds <= 0f) {
            return;
        }
        float dt = Math.min(seconds, .1f);
        boolean positionWasMoving = !mCenter.isSettled();
        mCenter.advance(dt);
        mWidth.advance(dt);
        mLift.advance(dt);
        mPuff.advance(dt);
        if (mReleaseWasRequested) {
            mLiftedFor = Math.min(mLiftedFor + dt, MINIMUM_LIFT_SECONDS);
        }
        if (mReleasePending && mLiftedFor >= MINIMUM_LIFT_SECONDS
                && Math.abs(mCenter.getValue() - mTargetCenter) <= 8f * mDensity) {
            mReleasePending = false;
            mReleaseWasRequested = false;
            mLift.target(0f, LENS_LIFT);
            retargetPuff(false);
        }
        if (positionWasMoving || mMovementPending) {
            updateFlex(dt, positionWasMoving);
        }
        mHorizontalFlex.advance(dt);
        mVerticalFlex.advance(dt);
        mFlexDrift.advance(dt);
        publish();
    }

    /** NavigationTabMotion.updateFlex (:282-316), with the ported loupeFlex. */
    private void updateFlex(float dt, boolean positionWasMoving) {
        // Self-heal: a poisoned low-pass series must not stick. The spec's
        // series tracks the live centre; re-seed it whenever it goes non-finite.
        if (!Float.isFinite(mFilteredPosition) || !Float.isFinite(mFilteredVelocity)
                || !Float.isFinite(mFilteredAcceleration)) {
            sLoggedFlexNaN = true;
            resetFlex();
        }
        float position = mCenter.getValue() / mDensity;
        float alpha = loupeLowPassAlpha(.3f, dt);
        float nextPosition = lerpT(mFilteredPosition, position, alpha);
        float nextVelocity = lerpT(mFilteredVelocity, (nextPosition - mFilteredPosition) / dt, alpha);
        float acceleration = (Math.abs(nextVelocity) - Math.abs(mFilteredVelocity)) / dt;
        mFilteredAcceleration = lerpT(mFilteredAcceleration, acceleration, alpha);
        mFilteredPosition = nextPosition;
        mFilteredVelocity = nextVelocity;
        mMovementPending = positionWasMoving || Math.abs(mFilteredPosition - position) > .01f
                || Math.abs(mFilteredVelocity) > .1f || Math.abs(mFilteredAcceleration) > 2f;
        // Rest latch: once the centre has been still and the series has quieted
        // down (loose bounds), pin movementPending false so the flex springs
        // ease to the resting identity instead of ringing on a decaying tail
        // (the visible idle twitch after a tab switch).
        boolean stillLoose = !positionWasMoving
                && Math.abs(mFilteredPosition - position) <= .1f
                && Math.abs(mFilteredVelocity) <= 1.0f
                && Math.abs(mFilteredAcceleration) <= 10f;
        mRestFrames = stillLoose ? mRestFrames + 1 : 0;
        if (mRestFrames >= 10) {
            mMovementPending = false;
        }
        float liveWidth = Math.max(mWidth.getValue() / mDensity + 16f * mLift.getValue(), 1f);
        float liveHeight = mState.dropletHeight.getValue() / mDensity + 16f * mLift.getValue();
        float sizeFraction = clamp((Math.min(liveWidth, liveHeight) - 37f) / 33f, 0f, 1f);
        if (sizeFraction != mFlexSizeFraction) {
            applyFlexSpec(sizeFraction);
        }
        LiquidMenuSpringSpec spring = mTracking ? mTrackingFlexSpec : mRestingFlexSpec;
        float[] flex = mMovementPending
                ? loupeFlex(mFilteredAcceleration, mFilteredVelocity, liveWidth, liveHeight)
                : new float[]{1f, 1f, 0f};
        // Envelope clamp: the loupe soft-clamp saturates near +/-30% of the
        // resting body; a misbehaving series must never push the lens past
        // that envelope (observed sx=0.5/sy=1.68 stretched the lens idle).
        flex[0] = clampFinite(flex[0], FLEX_MIN, FLEX_MAX);
        flex[1] = clampFinite(flex[1], FLEX_MIN, FLEX_MAX);
        flex[2] = clampFinite(flex[2], -liveWidth * 0.25f, liveWidth * 0.25f);
        // Hard rest: once the centre has been still for ~half a second the
        // flex springs return to the resting identity instead of lingering
        // on a perturbed target.
        boolean still = !positionWasMoving && Math.abs(mFilteredPosition - position) <= .01f
                && Math.abs(mFilteredVelocity) <= .1f && Math.abs(mFilteredAcceleration) <= 2f;
        mStillFrames = still ? mStillFrames + 1 : 0;
        if (mStillFrames > 30) {
            mStillFrames = 0;
            resetFlex();
        }
        if (sLoggedFlexNaN && !sFlexNaNLoggedOnce) {
            sFlexNaNLoggedOnce = true;
            LiquidGlassModule.logErr("flex low-pass was non-finite; re-seeded", null);
        }
        mHorizontalFlex.target(flex[0], spring);
        mVerticalFlex.target(flex[1], spring);
        mFlexDrift.target(flex[2] * mDensity, spring);
    }

    private void resetFlex() {
        mFilteredPosition = mCenter.getValue() / mDensity;
        mFilteredVelocity = 0f;
        mFilteredAcceleration = 0f;
        mMovementPending = false;
        mHorizontalFlex.reset(1f);
        mVerticalFlex.reset(1f);
        mFlexDrift.reset(0f);
    }

    private void moveTo(float center, float width, boolean tracking) {
        mTargetCenter = center;
        mTracking = tracking;
        mCenter.target(center, tracking ? TRACKING_CENTER : BOTTOM_RESTING_CENTER);
        mWidth.target(width, tracking ? BOTTOM_TRACKING_WIDTH : RESTING_WIDTH);
        schedule();
    }

    /* ---------------- publish ---------------- */

    private void publish() {
        ViewGroup row = mTabRowRef.get();
        if (row == null || tabCount(row) == 0) {
            return;
        }
        float dropletW = mState.dropletWidth.getValue();
        if (dropletW <= 0f) {
            return;
        }
        View host = mHostRef.get();
        if (host == null) {
            return;
        }
        float baseX;
        if (ViewGeom.positionIn(row, host, mPos)) {
            baseX = mPos[0] - host.getPaddingLeft();
        } else {
            baseX = row.getLeft() - host.getPaddingLeft();
        }
        // Finite guards: a non-finite value here would reach Compose sizes
        // (roundToInt throws on NaN) and take the host app down with it.
        float tx = baseX + mCenter.getValue() - dropletW / 2f;
        if (Float.isFinite(tx)) {
            mState.dropletTranslationX.setValue(tx);
        } else {
            logNonFinite("translationX", tx);
        }
        float lift = mLift.getValue();
        if (Float.isFinite(lift)) {
            mState.pressProgress.setValue(lift);
        } else {
            logNonFinite("pressProgress", lift);
        }
        setFinite(mState.dropletScaleX, mHorizontalFlex.getValue(), "scaleX");
        setFinite(mState.dropletScaleY, mVerticalFlex.getValue(), "scaleY");
        setFinite(mState.flexOffsetX, mFlexDrift.getValue(), "flexOffsetX");
        // One spec puff on the whole host (NavigationIndicatorGeometry.kt:35-36,
        // 14.55dp expansion for the 58dp bar), driven by the platter puff
        // spring: glass, droplet and the app's tabs ride along together.
        float puff = mPuff.getValue();
        float barLift = BAR_LIFT_DP * mDensity;
        float barScale = 1f + barLift * puff / Math.max(1f, mState.barWidth.getValue());
        if (Float.isFinite(barScale)) {
            host.setScaleX(barScale);
            host.setScaleY(barScale);
        } else {
            logNonFinite("barScale", barScale);
        }
    }

    /* ---------------- geometry ---------------- */

    private float fingerRowX(MotionEvent ev) {
        ViewGroup row = mTabRowRef.get();
        View host = mHostRef.get();
        if (row == null || host == null || !ViewGeom.positionIn(row, host, mPos)) {
            return mCenter.getValue();
        }
        return ev.getX() - mPos[0];
    }

    private static int tabCount(ViewGroup row) {
        return Math.max(1, TabBarBridge.tabCount(row));
    }

    /** Raw count; 0 means the row is empty or gone — callers must bail out. */
    private static int rawTabCount(ViewGroup row) {
        return row == null ? 0 : TabBarBridge.tabCount(row);
    }

    private static View tabAt(ViewGroup row, int index) {
        return TabBarBridge.tabAt(row, index);
    }

    private static float centerOf(View tab) {
        return tab == null ? 0f : tab.getLeft() + tab.getWidth() / 2f;
    }

    private static float widthOf(View tab) {
        return tab == null ? 0f : tab.getWidth();
    }

    private static int clampIndex(ViewGroup row, int index) {
        return Math.max(0, Math.min(index, TabBarBridge.tabCount(row) - 1));
    }

    private int selectedIndex(ViewGroup row) {
        for (int i = 0; i < row.getChildCount(); i++) {
            View tab = row.getChildAt(i);
            if (tab.isSelected()) {
                return i;
            }
        }
        return 0;
    }

    private int indexAt(ViewGroup row, float rowX) {
        for (int i = 0; i < row.getChildCount(); i++) {
            View tab = row.getChildAt(i);
            if (rowX < tab.getLeft() + tab.getWidth()) {
                return i;
            }
        }
        return row.getChildCount() - 1;
    }

    private int nearestIndex(ViewGroup row, float center) {
        int best = 0;
        float bestDistance = Float.MAX_VALUE;
        for (int i = 0; i < row.getChildCount(); i++) {
            float distance = Math.abs(centerOf((View) row.getChildAt(i)) - center);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = i;
            }
        }
        return best;
    }

    /* ---------------- ported loupe flex (IosLoupeMotion.kt) ---------------- */

    private static float loupeLowPassAlpha(float alphaPerFrame, float elapsedSeconds) {
        float frame = clamp(elapsedSeconds, 0f, MAX_FRAME_SECONDS) / REFERENCE_FRAME_SECONDS;
        return 1f - (float) Math.pow(1f - alphaPerFrame, frame);
    }

    /** IosLoupeMotion.kt:298 loupeLerp(amount, from, to) semantics. */
    private static float lerp(float amount, float from, float to) {
        return (1f - amount) * from + amount * to;
    }

    /** Kotlin/Compose lerp(start, stop, fraction) semantics, used where the
     *  spec sources (NavigationTabMotion.kt:285-288, :299-306, GlassBottomBar.kt:705)
     *  interpolate with the fraction last. Keeping both helpers explicit avoids
     *  transcribing the two spec lerp orders into one. */
    private static float lerpT(float from, float to, float fraction) {
        return from + (to - from) * fraction;
    }

    private static float loupeSoftClamp(float value, float lower, float upper) {
        float margin = (upper - lower) / 3f;
        if (margin <= 0f) {
            return clamp(value, lower, upper);
        }
        if (value > upper) {
            return upper + margin * (float) Math.tanh((value - upper) / margin * SOFT_CLAMP_SLOPE);
        }
        if (value < lower) {
            float floor = lower - margin;
            return floor + margin * ((float) Math.tanh((value - floor) / margin * SOFT_CLAMP_SLOPE
                    - SOFT_CLAMP_SLOPE) + 1f);
        }
        return value;
    }

    private float flexLowerBound(float dimension) {
        return Math.max(mFlexMinScale, (dimension - mFlexScalePoints) / dimension);
    }

    private float flexUpperBound(float dimension) {
        return Math.min(mFlexMaxScale, (dimension + mFlexScalePoints) / dimension);
    }

    /**
     * IosLoupeMotion.kt:352-388 loupeFlex, x-axis only (the tab bar drags
     * horizontally, NavigationTabMotion passes Offset(acceleration, 0)).
     * Returns {scaleX, scaleY, driftX}.
     */
    private float[] loupeFlex(float acceleration, float velocity, float width, float height) {
        if (acceleration == 0f) {
            return new float[]{1f, 1f, 0f};
        }
        float nx = acceleration / mFlexNormalization;
        float scaleX = 1f;
        float scaleY = 1f;
        float driftX = 0f;
        float widthLower = flexLowerBound(width);
        float widthUpper = flexUpperBound(width);
        float stretch = loupeSoftClamp(lerp(nx, 1f, widthUpper), widthLower, widthUpper);
        scaleX += stretch - 1f;
        float heightLower = flexLowerBound(height);
        float heightUpper = flexUpperBound(height);
        float squeeze = loupeSoftClamp(lerp(nx, 1f, heightLower), heightLower, heightUpper);
        scaleY += squeeze - 1f;
        driftX = (1f - stretch) * 0.5f * width * Math.signum(velocity);
        return new float[]{scaleX, scaleY, driftX};
    }

    private static boolean sLoggedNonFinite = false;

    private static void setFinite(androidx.compose.runtime.MutableFloatState state, float value, String tag) {
        if (Float.isFinite(value)) {
            state.setValue(value);
        } else {
            logNonFinite(tag, value);
        }
    }

    private static void logNonFinite(String tag, float value) {
        if (!sLoggedNonFinite) {
            sLoggedNonFinite = true;
            LiquidGlassModule.logErr("non-finite motion value " + tag + " = " + value, null);
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** NaN-safe clamp: a non-finite value falls back to the neutral 1. */
    private static float clampFinite(float v, float lo, float hi) {
        return Float.isFinite(v) ? clamp(v, lo, hi) : 1f;
    }
}
