package io.github.liuran001.mmliquidglass;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;

public final class LiquidGlassHostLayout extends FrameLayout {

    static final Object GLASS_TAG = new Object();

    private final ViewGroup mSampleRoot;
    private boolean mDarkMode;

    /**
     * Re-reads dark/light so theme switches follow the app live. Asked on every
     * frame, run at most every 300ms and once more after the frames stop: a
     * theme switch redraws the screen for only a handful of frames.
     */
    private final ClockThrottle mThemeProbe = new ClockThrottle(300L, this::probeTheme);
    private boolean mThemeProbed;

    /**
     * The Glasmio overlay this host feeds. Set once the renderer attaches;
     * theme changes are pushed into its dark/light state.
     */
    private GlasmioOverlayState mOverlayState;

    void setOverlayState(GlasmioOverlayState state) {
        mOverlayState = state;
        // Initialise from the already-resolved theme rather than waiting for
        // a transition that may never occur.
        state.dark.setValue(mDarkMode);
    }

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
    private int mShadowPad;

    void setupShadow(float density, boolean night) {
        mShadowPad = Math.round(density * 14f);
        setPadding(mShadowPad, mShadowPad, mShadowPad, mShadowPad);
    }

    int shadowPad() {
        return mShadowPad;
    }

    /**
     * Optional gesture owner. It gets first refusal on every touch, but is
     * expected to claim only drags so WeChat's own tab views keep their taps.
     */
    interface DragHandler {
        boolean onIntercept(android.view.MotionEvent ev);
        boolean onTouch(android.view.MotionEvent ev);
    }

    private DragHandler mDragHandler;
    private final int mTouchSlop;
    private float mGestureDownX;
    private float mGestureDownY;
    private boolean mAncestorsBlocked;

    void setDragHandler(DragHandler handler) {
        mDragHandler = handler;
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
    private void protectGestureFromAncestors(android.view.MotionEvent ev) {
        int action = ev.getActionMasked();
        android.view.ViewParent parent = getParent();
        if (parent == null) {
            return;
        }
        if (action == android.view.MotionEvent.ACTION_DOWN) {
            mGestureDownX = ev.getX();
            mGestureDownY = ev.getY();
            mAncestorsBlocked = true;
            parent.requestDisallowInterceptTouchEvent(true);
            return;
        }
        if (action == android.view.MotionEvent.ACTION_MOVE && mAncestorsBlocked) {
            float dx = ev.getX() - mGestureDownX;
            float dy = ev.getY() - mGestureDownY;
            // QQTabWidget's native upward action fires after 50 px. Releasing
            // before that would let the outer drawer cancel the child first.
            float verticalRelease = Math.max(mTouchSlop, 50f);
            if (Math.abs(dy) > verticalRelease && Math.abs(dy) > Math.abs(dx)) {
                mAncestorsBlocked = false;
                parent.requestDisallowInterceptTouchEvent(false);
            }
            return;
        }
        if ((action == android.view.MotionEvent.ACTION_UP
                || action == android.view.MotionEvent.ACTION_CANCEL)
                && mAncestorsBlocked) {
            mAncestorsBlocked = false;
            parent.requestDisallowInterceptTouchEvent(false);
        }
    }

    @Override
    public boolean onInterceptTouchEvent(android.view.MotionEvent ev) {
        protectGestureFromAncestors(ev);
        try {
            if (mDragHandler != null && mDragHandler.onIntercept(ev)) {
                return true;
            }
        } catch (Throwable t) {
            LiquidGlassModule.logErr("drag intercept failed", t);
        }
        return super.onInterceptTouchEvent(ev);
    }

    @Override
    public boolean onTouchEvent(android.view.MotionEvent ev) {
        protectGestureFromAncestors(ev);
        try {
            if (mDragHandler != null && mDragHandler.onTouch(ev)) {
                return true;
            }
        } catch (Throwable t) {
            LiquidGlassModule.logErr("drag touch failed", t);
        }
        return super.onTouchEvent(ev);
    }

    private ViewTreeObserver.OnPreDrawListener mPreDrawListener;

    /** The app's own bar, kept so the theme can be re-read off its labels. */
    private ViewGroup mBar;

    LiquidGlassHostLayout(Context context, ViewGroup sampleRoot, ViewGroup bar) {
        super(context);
        mSampleRoot = sampleRoot;
        mBar = bar;
        mTouchSlop = android.view.ViewConfiguration.get(context).getScaledTouchSlop();
        Boolean detected = detectDarkFromText(bar);
        mDarkMode = resolveDark(context, detected);
        setTag(GLASS_TAG);
        LiquidGlassModule.log(android.util.Log.INFO,
                "host created: sdk=" + Build.VERSION.SDK_INT
                        + " dark=" + mDarkMode + " source=" + darkSource(detected)
                        + " uiMode=" + isSystemNight(context)
                        + " textProbe=" + detected);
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
    private static boolean resolveDark(Context context, Boolean textProbe) {
        HostApp app = LiquidGlassModule.app();
        if (app != null && app.preferTextColorProbe && textProbe != null) {
            return textProbe;
        }
        return isSystemNight(context);
    }

    private static String darkSource(Boolean textProbe) {
        HostApp app = LiquidGlassModule.app();
        return app != null && app.preferTextColorProbe && textProbe != null
                ? "text-color" : "uiMode";
    }

    @SuppressWarnings("unused")
    private static boolean isSystemNight(Context context) {
        int mode = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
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
    static Boolean detectDarkFromText(ViewGroup bar) {
        if (bar == null) {
            return null;
        }
        try {
            java.util.HashMap<Integer, Integer> votes = new java.util.HashMap<>();
            collectTextColors(bar, votes);
            int best = 0;
            int bestCount = 0;
            for (java.util.Map.Entry<Integer, Integer> e : votes.entrySet()) {
                if (e.getValue() > bestCount) {
                    bestCount = e.getValue();
                    best = e.getKey();
                }
            }
            if (bestCount == 0) {
                return null;
            }
            float lum = (0.299f * Color.red(best)
                    + 0.587f * Color.green(best)
                    + 0.114f * Color.blue(best)) / 255f;
            return lum > 0.5f;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void collectTextColors(View v, java.util.Map<Integer, Integer> votes) {
        if (v.getVisibility() != VISIBLE) {
            return;
        }
        if (v instanceof android.widget.TextView) {
            android.widget.TextView tv = (android.widget.TextView) v;
            // Badges carry a background drawable; plain labels do not.
            if (tv.getBackground() == null && tv.getText() != null
                    && tv.getText().length() > 0) {
                android.content.res.ColorStateList csl = tv.getTextColors();
                if (csl != null) {
                    int col = csl.getDefaultColor() | 0xFF000000;
                    Integer prev = votes.get(col);
                    votes.put(col, prev == null ? 1 : prev + 1);
                }
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectTextColors(vg.getChildAt(i), votes);
            }
        }
    }

    void attach() {
        detach();
        // The pre-draw hook only feeds the throttled theme probe now; the
        // Glasmio layers re-record their backdrops from their own draw
        // listeners (GlasmioOverlay.attachStaleWatch).
        mPreDrawListener = () -> {
            if (isAttachedToWindow()
                    && getVisibility() == VISIBLE
                    && getWidth() > 0 && getHeight() > 0) {
                mThemeProbe.request();
            }
            return true;
        };
        mSampleRoot.getViewTreeObserver().addOnPreDrawListener(mPreDrawListener);
        playRevealAnimation();
    }

    void detach() {
        if (mPreDrawListener != null) {
            mSampleRoot.getViewTreeObserver().removeOnPreDrawListener(mPreDrawListener);
            mPreDrawListener = null;
        }
        mThemeProbe.cancel();
    }

    @Override
    protected void onDetachedFromWindow() {
        detach();
        super.onDetachedFromWindow();
    }

    /** Reads dark/light through the same signal {@link #resolveDark} picked at install. */
    private void probeTheme() {
        // Only walk the labels for the apps that are decided by them; for the
        // rest this stays the config read it always was.
        HostApp app = LiquidGlassModule.app();
        Boolean probe = app != null && app.preferTextColorProbe
                ? detectDarkFromText(mBar) : null;
        boolean detected = resolveDark(getContext(), probe);
        if (!mThemeProbed) {
            mThemeProbed = true;
            LiquidGlassModule.log(android.util.Log.INFO,
                    "theme probe first sample: dark=" + detected
                            + " current=" + mDarkMode);
        }
        if (detected != mDarkMode) {
            mDarkMode = detected;
            if (mOverlayState != null) {
                mOverlayState.dark.setValue(mDarkMode);
            }
            LiquidGlassModule.log(android.util.Log.INFO,
                    "theme switched: dark=" + mDarkMode);
        }
    }

    /* ---------------- liquid motion ---------------- */

    private void playRevealAnimation() {
        try {
            setPivotX(getWidth() * 0.5f);
            setPivotY(getHeight());
            setScaleY(0.86f);
            setAlpha(0f);
            animate().alpha(1f).scaleY(1f)
                    .setDuration(380L)
                    .setInterpolator(new OvershootInterpolator(1.1f))
                    .withEndAction(() -> {
                        // The press puff (DropletDragController) scales this view
                        // around its centre; restore the centre pivot the reveal
                        // animation moved to the bottom edge.
                        setPivotX(getWidth() * 0.5f);
                        setPivotY(getHeight() * 0.5f);
                    })
                    .start();
        } catch (Throwable ignored) {
        }
    }

}
