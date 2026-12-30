package io.github.a23bc.liquidglass

import android.app.Activity
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.FrameLayout

import java.lang.ref.WeakReference
import java.lang.reflect.Method

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Moves the host app's bottom tab bar into a floating liquid-glass pill.
 *
 * <p>Unlike the HeyBox original this is ported from, no layout surgery on the
 * content area is needed. Both supported apps already lay the content out at
 * full screen height with the tab bar floating over it inside a FrameLayout —
 * WeChat's {@code CustomViewPager}, QQ's {@code tabcontent} — so the backdrop
 * the glass refracts is there from the start. We only reparent the bar and
 * strip the solid colour the app paints behind it.
 *
 * <p>Nothing below names a class: the bar arrives already located (see
 * {@link TabBarBridge}) and everything from there on is geometry.
 */
class LiquidGlassInstaller private constructor() {

    companion object {

        /**
         * Retry budget for the first layout pass after the home activity resumes.
         * Both apps build their home screen asynchronously (WeChat's
         * FirstScreenFrameLayout and blink preloading; QQ's SplashActivity, which
         * may sit on a login screen first), so the bar can show up seconds after
         * onResume. This polling is only a safety net — the primary trigger is the
         * tab-switch hook.
         */
        private const val MAX_ATTEMPTS = 40
        private const val RETRY_DELAY_MS = 250L

        /**
         * Keeps WeChat's pinned-chat fold toggle clear of the floating glass
         * bar. WeChat parks the toggle's overlay at the OLD native bar top --
         * measured 2902 on a 1440x3168 screen (3168 - 266 old footprint of
         * nav inset + bar) -- while the pill top sits at host top + padding
         * (2866 there), leaving the overlay 36px inside the pill. The overlay
         * floats under MainUIView, not under the scrolling row, so it never
         * moves with the list. Self-healing translationY: each pass sets it
         * so the overlay's bottom equals the pill top, measured against its
         * natural (offset-free) position, so WeChat's resets and re-layouts
         * converge.
         */
        private var sFoldGuardListener: ViewTreeObserver.OnGlobalLayoutListener? = null
        private var sFoldGuardErrLogged = false

        /**
         * Coalesces layout bursts and per-frame pre-draw requests into at
         * most one guard pass per interval. Posted, never inline: the pass
         * writes translationY and must not run inside the draw pass that
         * asks for it (ClockThrottle contract).
         */
        private val sFoldGuardThrottle = ClockThrottle(200L) {
            ensureFoldToggleClearsBar()
        }
        private fun ensureFoldToggleClearsBar() {
            if (LiquidGlassModule.app() != HostApp.WECHAT) {
                return
            }
            try {
                ensureFoldToggleClearsBarNow()
            } catch (t: Throwable) {
                // A throw out of a layout or pre-draw callback must never
                // surface in the host's own frame; log once per process.
                if (!sFoldGuardErrLogged) {
                    sFoldGuardErrLogged = true
                    LiquidGlassModule.logErr("fold guard failed", t)
                }
            }
        }

        private fun ensureFoldToggleClearsBarNow() {
            val host = sHostRef.get() ?: return
            val root = host.getRootView() as? ViewGroup ?: return
            val hostLoc = IntArray(2)
            host.getLocationOnScreen(hostLoc)
            val rootLoc = IntArray(2)
            root.getLocationOnScreen(rootLoc)
            val pillTop = hostLoc[1] + host.getPaddingTop() - rootLoc[1]
            // Walk from the activity root, not the pager: at the end of the
            // list WeChat may hang the fold row outside the ViewPager page.
            val toggle = findFoldToggle(root, rootLoc[1], pillTop) ?: return
            sFoldPinToggle = WeakReference(toggle)
            val loc = IntArray(2)
            toggle.getLocationOnScreen(loc)
            val bottom = (loc[1] - rootLoc[1] + toggle.getHeight()).toFloat()
            val naturalBottom = bottom - toggle.translationY
            val desired = pillTop - naturalBottom
            if (desired != toggle.translationY) {
                toggle.translationY = desired
            }
            sFoldPinLastTy = toggle.translationY
        }

        /**
         * Finds the fold toggle: DFS to the visible fold label (recycled,
         * zero-size labels are skipped), then walk up to the first clickable
         * ancestor -- the floating overlay WeChat nests a few LinearLayouts
         * deep under MainUIView. Returned only when its on-screen bottom
         * actually crosses the pill top; an overlay still above the pill is
         * correctly placed and is left alone.
         */
        private fun findFoldToggle(v: View, rootY: Int, pillTop: Int, depth: Int = 0): View? {
            if (depth > 24) {
                return null
            }
            if (v is android.widget.TextView) {
                val text = v.text?.toString() ?: ""
                if (!text.startsWith("折叠置顶聊天") && !text.startsWith("展开置顶聊天")) {
                    return null
                }
                if (v.getWidth() <= 0 || v.getHeight() <= 0) {
                    // Recycled, off-screen row holder: not the visible toggle.
                    return null
                }
                // Label found: the toggle is the first clickable ancestor.
                // WeChat nests it a few LinearLayouts deep inside the row;
                // the row itself is not clickable, the overlay is.
                var pv: View? = v.parent as? View
                while (pv != null) {
                    if (pv.isClickable) {
                        val plo = IntArray(2)
                        pv.getLocationOnScreen(plo)
                        val bottom = plo[1] - rootY + pv.getHeight()
                        // Validate the match before writing anything: the fold
                        // overlay floats under the full-screen root, while list
                        // rows and expand-state headers that share the label
                        // text live inside a scroller. Translating one of those
                        // would shift list geometry (user-visible corruption),
                        // so reject and let the caller keep searching.
                        val plausible = pv.getHeight() in 100..400
                                && pv.isShown
                                && !insideScroller(pv, 4)
                        if (plausible && bottom > pillTop) {
                            return pv
                        }
                        return null
                    }
                    pv = pv.parent as? View
                }
                return null
            }
            if (v is ViewGroup) {
                for (i in 0 until v.getChildCount()) {
                    val hit = findFoldToggle(v.getChildAt(i), rootY, pillTop, depth + 1)
                    if (hit != null) {
                        return hit
                    }
                }
            }
            return null
        }

        private fun insideScroller(v: View, levels: Int): Boolean {
            var p: View? = v.parent as? View
            var i = 0
            while (p != null && i < levels) {
                val name = p.javaClass.name
                if (name.contains("RecyclerView") || name.contains("ListView")
                        || name.contains("ScrollView")) {
                    return true
                }
                p = p.parent as? View
                i++
            }
            return false
        }

        /** Scratch for on-screen positions; every use is on the UI thread. */
        private val sLoc = IntArray(2)
        /** Scratch for host-relative positions; every use is on the UI thread. */
        private val sPos = IntArray(2)
        private var sKeepFailed = false
        private var sActivityRef: WeakReference<Activity> = WeakReference(null)
        private var sHostRef: WeakReference<LiquidGlassHostLayout> = WeakReference(null)
        private var sDropletRef: WeakReference<View> = WeakReference(null)
        private var sTabRowRef: WeakReference<ViewGroup> = WeakReference(null)
        private var sPagerRef: WeakReference<ViewGroup> = WeakReference(null)
        private var sLastIndex = -1
        private var sTabViewRef: WeakReference<View> = WeakReference(null)
        private var sGlassRef: WeakReference<View> = WeakReference(null)
        private var sDrag: DropletDragController? = null
        /** Identity/children fingerprint of the row the renderer is currently bound to. */
        private var sTabStructureSignature = 0
        private var sTabStructureRefreshPosted = false
        /**
         * Uptime since which the live tab row has been unusable while the old
         * binding is dead too, or 0. Timed rather than counted in frames: with
         * nothing moving no frames come, and the wait would never run out.
         */
        private var sTabRowEmptySinceMs = 0L
        private const val TAB_ROW_EMPTY_GIVE_UP_MS = 2000L
        /** Content height established during install, before QQ's navigation reserve. */
        private var sBarHeight = 0
        /**
         * Last real navigation-bar inset seen before our edge-to-edge listener
         * strips it from the app's view tree. Kept across Activity recreation: QQ
         * rebuilds SplashActivity when its skin follows system day/night, while the
         * DecorView (and therefore the stripping listener) can survive long enough
         * for the replacement tab bar to report an inset of zero.
         */
        private var sNavigationInset = 0
        /** The app's own frosted strip and the bar's hairline, held hidden. */
        private var sBlurLayerRef: WeakReference<View> = WeakReference(null)
        private var sHairlineRef: WeakReference<View> = WeakReference(null)
        private var sBlurRelit = false
        /** The Glasmio overlay state feeding pill and droplet; null until attached. */
        private var sOverlayState: GlasmioOverlayState? = null
        /** Geometry the droplet's size and offset were last computed against. */
        private var sDropletGeometryKey = 0
        private var sDropletLogged = false

        /**
         * How long the stock bar stays hidden before it is handed back. Sized to
         * outlast the install polling above, so a slow cold start does not flash
         * the original bar a beat before the pill replaces it.
         */
        private const val REVEAL_TIMEOUT_MS = 8000L

        /**
         * Keeps the app's own bar invisible until the pill takes it over.
         *
         * <p>Installing cannot happen before the first layout, and the app has drawn
         * its own bar by then — which reads as a flash of the original on every cold
         * start. Hooking the bar's constructor would be the natural place to catch
         * it, but Tinker means the class our loader resolves is not the one the live
         * view comes from, so the hook never fires. Matching on the class name from
         * a pre-draw listener sidesteps that entirely, and pre-draw is the last
         * point before anything reaches the screen.
         *
         * <p>The timeout hands the bar back if the pill never arrives: a permanently
         * invisible tab bar would be far worse than a flash.
         */
        private fun hideStockBarUntilInstalled(decor: View) {
            decor.getViewTreeObserver().addOnPreDrawListener(
                    object : ViewTreeObserver.OnPreDrawListener {
                        private val deadline: Long =
                                android.os.SystemClock.uptimeMillis() + REVEAL_TIMEOUT_MS
                        private var bar: View? = null

                        override fun onPreDraw(): Boolean {
                            if (bar == null || bar!!.getParent() == null) {
                                bar = TabBarBridge.findTabView(decor)
                            }
                            val currentBar = bar
                            val installed = currentBar != null
                                    && currentBar.getParent() is LiquidGlassHostLayout
                            val expired =
                                    android.os.SystemClock.uptimeMillis() > deadline
                            if (installed || expired) {
                                if (currentBar != null && !installed) {
                                    currentBar.setAlpha(1f)
                                    if (currentBar.getParent() is ViewGroup) {
                                        showOwnBlurLayers(currentBar.getParent() as ViewGroup)
                                    }
                                    LiquidGlassModule.log(android.util.Log.WARN,
                                            "pill never took over, stock bar restored")
                                }
                                decor.getViewTreeObserver().removeOnPreDrawListener(this)
                            } else if (currentBar != null && currentBar.getAlpha() != 0f) {
                                currentBar.setAlpha(0f)
                                // QQ's own frosted strip is a separate view and
                                // stays lit with the bar faded out, which reads as
                                // a grey band across the bottom for the whole cold
                                // start. It goes at the same moment the bar does.
                                if (currentBar.getParent() is ViewGroup) {
                                    hideOwnBlurLayers(currentBar.getParent() as ViewGroup, currentBar)
                                }
                            }
                            return true
                        }
                    })
        }

        @JvmStatic
        fun scheduleInstall(activity: Activity) {
            // Kept for extendUnderNavBar: WeChat's views hand out a context that does
            // not wrap the Activity, so the window is not reachable from them.
            sActivityRef = WeakReference(activity)
            val decor = activity.getWindow().getDecorView()
            if (sHostRef.get() == null) {
                hideStockBarUntilInstalled(decor)
            }
            decor.post { tryInstall(activity, decor, 0) }
        }

        private fun tryInstall(activity: Activity, decor: View, attempt: Int) {
            try {
                if (activity.isFinishing() || activity.isDestroyed()) {
                    return
                }
                // Only skip if the pill is live in *this* window. WeChat's process
                // outlives a swipe-away from recents, so these statics still point at
                // the destroyed Activity's host — treating that as "already installed"
                // left the relaunched LauncherUI with its stock bar.
                val live = sHostRef.get()
                if (live != null && live.isAttachedToWindow()
                        && live.getRootView() == decor.getRootView()) {
                    // Nothing to install, but coming back from a chat or any other
                    // screen rebuilds the window state: the navigation inset is
                    // applied again and the dead strip at the bottom re-opens.
                    reassertBottom(activity)
                    return
                }
                if (live != null) {
                    resetState()
                }
                val tabView = TabBarBridge.locateTabView(decor)
                if (tabView == null) {
                    if (attempt < MAX_ATTEMPTS) {
                        decor.postDelayed(
                                { tryInstall(activity, decor, attempt + 1) },
                                RETRY_DELAY_MS)
                    } else {
                        LiquidGlassModule.log(android.util.Log.WARN,
                                "tab bar not found after " + MAX_ATTEMPTS
                                        + " attempts, giving up; tree="
                                        + TabBarBridge.describeTree(decor))
                    }
                    return
                }
                install(tabView)
            } catch (t: Throwable) {
                LiquidGlassModule.logErr("install failed", t)
            }
        }

        /** Drops references to a previous Activity's views so a relaunch reinstalls. */
        private fun resetState() {
            val staleHost = sHostRef.get()
            val staleListener = sFoldGuardListener
            if (staleListener != null) {
                staleHost?.getRootView()?.viewTreeObserver
                        ?.removeOnGlobalLayoutListener(staleListener)
                sFoldGuardListener = null
            }
            sFoldGuardThrottle.cancel()
            sHostRef = WeakReference(null)
            sTabViewRef = WeakReference(null)
            sGlassRef = WeakReference(null)
            sDropletRef = WeakReference(null)
            sTabRowRef = WeakReference(null)
            sPagerRef = WeakReference(null)
            sDrag = null
            sTabStructureSignature = 0
            sTabStructureRefreshPosted = false
            sTabRowEmptySinceMs = 0L
            sBarHeight = 0
            sBlurLayerRef = WeakReference(null)
            sHairlineRef = WeakReference(null)
            sNavBgRef = WeakReference(null)
            sBlurRelit = false
            sLastIndex = -1
            sOverlayState = null
            sDropletGeometryKey = 0
            sDropletLogged = false
            sPaddedScrollers.clear()
            sScrollPrevTops.clear()
            sFoldPinToggle = null
            sFoldPinLastTy = 0f
            sFoldPinLastTop = Int.MIN_VALUE
            sFoldPinTopStable = 0
            sListScrollingMs = 0L
            sFoldHeartbeat.removeCallbacks(sFoldHeartbeatTask)
            sFoldClipActive = false
            sFoldClipLastTop = Int.MIN_VALUE
            sFoldClipLastMoveMs = 0L
            sScrollerPad = 0
            sPageBarDisagreeSinceMs = 0L
            LiquidGlassModule.log(android.util.Log.INFO,
                    "stale host from a previous Activity dropped, reinstalling")
        }

        /**
         * The pager the glass is currently refracting, or null before the first
         * install. Re-read on every use rather than captured: {@link #resetState}
         * drops it when an Activity is recreated and the next install publishes a
         * fresh instance, so a cached reference would go stale for the rest of the
         * process.
         */
        @JvmStatic
        fun currentPager(): ViewGroup? {
            return sPagerRef.get()
        }

        private fun install(tabView: ViewGroup) {
            val parent = tabView.getParent() as? ViewGroup
            if (parent == null) {
                return
            }
            if (parent is LiquidGlassHostLayout) {
                return // already installed
            }

            val backdrop = findBackdrop(parent, tabView)
            if (backdrop == null) {
                LiquidGlassModule.log(android.util.Log.WARN,
                        "no backdrop sibling found, glass would refract nothing")
                return
            }

            val index = parent.indexOfChild(tabView)
            if (index < 0) {
                return
            }
            val originalLp = tabView.getLayoutParams()

            val ctx = tabView.getContext()
            val density = ctx.getResources().getDisplayMetrics().density
            val bottomOffset = (density * GlassConfig.barOffsetDp).roundToInt()

            val navigationInset = rememberNavigationInset(parent)

            val host = LiquidGlassHostLayout(ctx, backdrop, tabView)

            val navReserve = tabView.getPaddingBottom()
            // Read before the drop lands: the bar is still laid out at its old
            // height here, and the reserve is exactly what the pill must not keep.
            val tabRow = TabBarBridge.findTabRow(tabView)
            val barHeight = contentBarHeight(tabRow, tabView.getHeight() - navReserve)

            // The floating bar is width(IntrinsicSize.Min) — it hugs its tabs
            // and floats centred, rather than stretching edge to edge. The width has
            // to be resolved up front and pinned: leaving the host WRAP_CONTENT makes
            // the MATCH_PARENT glass layer measure to zero and vanish.
            // The shadow is drawn inside the host's own padding — setElevation never
            // renders anything in this view tree — so the host is inflated by that
            // much and pulled back down by the same amount.
            host.setupShadow(density)
            val shadowPad = host.shadowPad()

            val geometry = TabGeometrySnapshot(tabView, tabRow)
            // The glass layers fill whatever the host measures them at, so a
            // WRAP_CONTENT host would stretch to the whole screen on the first
            // compose pass. Pin the height to the bar whenever it is known; a
            // bar that was not laid out yet is re-pinned from syncDropletSize.
            // Glasmio portrait capsule height = NavigationBarSurfaceHeight = 58dp
            // (GlassBottomBar.kt:148); the native bar centres inside that band.
            val hostLp = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (density * 58f).roundToInt() + shadowPad * 2,
                    android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL)
            // The navigation inset only counts once the window reaches under it —
            // either because extendUnderNavBar grew it or because the app already
            // draws edge to edge. Short of that the pill's parent stops above the
            // gesture bar, and adding it again floats the pill far too high. Left
            // out here and applied below, once that is known.
            // Anchored on the parent, not the bar: the bar is about to be detached,
            // and a detached view reports no insets at all. Reading from it later
            // would silently drop the correction and let the bar sink onto the
            // gesture pill.
            hostLp.bottomMargin = bottomOffset - shadowPad
            val tabLp = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    if (barHeight > 0) barHeight else ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.FILL_HORIZONTAL)

            // The native bar must never be left detached. All potentially failing
            // setup above runs while it still belongs to the app; this small
            // structural transaction either installs both levels or puts the bar
            // straight back at its original index.
            try {
                parent.removeView(tabView)
                parent.addView(host, index, hostLp)
                host.addView(tabView, tabLp)
            } catch (t: Throwable) {
                restoreAfterFailedReparent(parent, tabView, host, index, originalLp)
                LiquidGlassModule.logErr("could not reparent the stock tab bar", t)
                return
            }

            try {
                dropNavReserve(tabView)
                // Glasmio portrait bottom-bar geometry, shared with the QQ
                // topology refresh so both hosts end up with identical bars.
                applyGlasmioBarGeometry(host, tabRow!!, density)
            } catch (t: Throwable) {
                try {
                    geometry.restore(density)
                } catch (restoreError: Throwable) {
                    LiquidGlassModule.logErr("could not restore stock tab geometry",
                            restoreError)
                }
                restoreAfterFailedReparent(parent, tabView, host, index, originalLp)
                LiquidGlassModule.logErr("could not size the floating tab bar", t)
                return
            }

            // Safe to show again: the glass goes in below it in this same pass, so
            // the two appear together.
            tabView.setAlpha(1f)

            sHostRef = WeakReference(host)
            sTabViewRef = WeakReference(tabView)
            sTabRowRef = WeakReference(tabRow)
            sTabStructureSignature = tabStructureSignature(tabRow)
            sTabStructureRefreshPosted = false
            sPagerRef = WeakReference(backdrop)
            sBarHeight = barHeight
            sLastIndex = -1

            TabBarBridge.tryHookPager(backdrop)

            // Cosmetic cleanup cannot invalidate the structural install. If an app
            // skin changes one of these details, keep the functional floating bar
            // and report the degraded effect rather than trying to tear it back out.
            try {
                hideOwnBlurLayers(parent, tabView)
                hideBarHairline(parent, tabView)
                stripSolidBackgrounds(tabView)
                disableTabWidgetStrips(tabView)
            } catch (t: Throwable) {
                LiquidGlassModule.logErr("could not remove all stock tab chrome", t)
            }

            // The label size is cosmetic in the same sense: it lives on the
            // host's own TextViews, and a host that refuses the change keeps
            // its stock labels rather than losing the bar.
            try {
                applySpecTabLabelTreatment(tabRow)
            } catch (t: Throwable) {
                LiquidGlassModule.logErr("could not apply the spec tab label treatment", t)
            }

            // QQ is the one host where the inset counts without us growing the
            // window: extendUnderNavBar bails out there on purpose (see it for
            // why), but QQ already lays its own decor out edge to edge, so the
            // pill's parent does reach under the gesture bar and the correction is
            // owed all the same.
            val insetCounts = extendUnderNavBar(ctx)
                    || LiquidGlassModule.app() == HostApp.QQ
            if (insetCounts) {
                hostLp.bottomMargin = bottomOffset - shadowPad + navigationInset
                host.setLayoutParams(hostLp)
                // The first real insets dispatch can arrive either side of host
                // creation. Re-read the shared cache on the next UI turn so both
                // orders converge on the same bottom anchor.
                host.post { syncHostBottomInset(host, sNavigationInset) }
            }

            // Open up clipping all the way to the content root: the droplet grows
            // past the pill while dragging, and any ancestor still clipping its
            // children would shear that overflow off.
            unclipAncestors(parent)
            attachRenderer(ctx, host, backdrop, density)
            installSelectionWatcher(host)
        sFoldHeartbeat.postDelayed(sFoldHeartbeatTask, 500L)
            watchBottomInset(host, backdrop)

            host.getViewTreeObserver().addOnGlobalLayoutListener(
                    object : ViewTreeObserver.OnGlobalLayoutListener {
                        private var done = false

                        override fun onGlobalLayout() {
                            if (done) {
                                return
                            }
                            done = true
                            host.getViewTreeObserver().removeOnGlobalLayoutListener(this)
                            host.attach()
                            syncDropletSize(TabBarBridge.currentIndex(tabView))
                            extendPagesToBottom(backdrop)
                            // The window grows a beat after the flag is set, and the
                            // pages have to be re-stretched into the room that frees.
                            host.postDelayed({ extendPagesToBottom(backdrop) }, 500L)
                            LiquidGlassModule.log(android.util.Log.INFO,
                                    "liquid glass installed: hostW=" + host.getWidth()
                                            + " hostH=" + host.getHeight()
                                            + " barH=" + tabView.getHeight()
                                            + " children=" + host.getChildCount())
                            // Layout events miss WeChat's translation-only
                            // animation pass, so the per-frame pre-draw path
                            // requests the same throttle.
                            val root0 = host.getRootView()
                            if (root0 != null && sFoldGuardListener == null) {
                                sFoldGuardListener =
                                        ViewTreeObserver.OnGlobalLayoutListener {
                                            sFoldGuardThrottle.request()
                                        }
                                root0.viewTreeObserver.addOnGlobalLayoutListener(sFoldGuardListener)
                            }
                        }
                    })
        }

        /** Restores the app-owned bar if the two-level reparent cannot complete. */
        private fun restoreAfterFailedReparent(
                parent: ViewGroup, tabView: View, host: LiquidGlassHostLayout,
                index: Int, originalLp: ViewGroup.LayoutParams?) {
            try {
                if (tabView.getParent() is ViewGroup
                        && tabView.getParent() != parent) {
                    (tabView.getParent() as ViewGroup).removeView(tabView)
                }
                if (host.getParent() is ViewGroup) {
                    (host.getParent() as ViewGroup).removeView(host)
                }
                if (tabView.getParent() == null) {
                    val safeIndex = max(0, min(index, parent.getChildCount()))
                    if (originalLp != null) {
                        parent.addView(tabView, safeIndex, originalLp)
                    } else {
                        parent.addView(tabView, safeIndex)
                    }
                }
                tabView.setAlpha(1f)
            } catch (restoreError: Throwable) {
                LiquidGlassModule.logErr("could not restore the stock tab bar", restoreError)
            }
        }

        /** Reversible geometry touched while turning equal-width tabs into a pill. */
        private class TabGeometrySnapshot(tabView: View, row: ViewGroup?) {
            private val mTabView: View
            private val mTabPadding = IntArray(4)
            private val mRow: ViewGroup?
            private val mRowPadding = IntArray(4)
            private val mTabs: Array<View?>
            private val mWidths: IntArray
            private val mWeights: FloatArray
            private val mHadLayoutParams: BooleanArray

            init {
                mTabView = tabView
                mTabPadding[0] = tabView.getPaddingLeft()
                mTabPadding[1] = tabView.getPaddingTop()
                mTabPadding[2] = tabView.getPaddingRight()
                mTabPadding[3] = tabView.getPaddingBottom()
                mRow = row
                val count = if (row == null) 0 else row.getChildCount()
                mTabs = arrayOfNulls(count)
                mWidths = IntArray(count)
                mWeights = FloatArray(count)
                mHadLayoutParams = BooleanArray(count)
                if (row != null) {
                    mRowPadding[0] = row.getPaddingLeft()
                    mRowPadding[1] = row.getPaddingTop()
                    mRowPadding[2] = row.getPaddingRight()
                    mRowPadding[3] = row.getPaddingBottom()
                    for (i in 0 until count) {
                        val tab = row.getChildAt(i)
                        mTabs[i] = tab
                        val lp = tab.getLayoutParams()
                        if (lp == null) {
                            continue
                        }
                        mHadLayoutParams[i] = true
                        mWidths[i] = lp.width
                        mWeights[i] = if (lp is android.widget.LinearLayout.LayoutParams)
                            lp.weight else 0f
                    }
                }
            }

            fun restore(density: Float) {
                mTabView.setPadding(mTabPadding[0], mTabPadding[1],
                        mTabPadding[2], mTabPadding[3])
                if (mRow == null) {
                    return
                }
                applyQqIconOnlyAlignment(mRow, false, density)
                restoreQqLabelTopAnchor(mRow)
                mRow.setPadding(mRowPadding[0], mRowPadding[1],
                        mRowPadding[2], mRowPadding[3])
                for (i in mTabs.indices) {
                    if (!mHadLayoutParams[i]) {
                        continue
                    }
                    val tab = mTabs[i]!!
                    val lp = tab.getLayoutParams()
                    if (lp == null) {
                        continue
                    }
                    lp.width = mWidths[i]
                    if (lp is android.widget.LinearLayout.LayoutParams) {
                        lp.weight = mWeights[i]
                    }
                    tab.setLayoutParams(lp)
                }
            }
        }

        private const val EXTEND_TAG_KEY = 0x7F5A0001

        /**
         * Lets every page's content run to the bottom of the screen, so the list
         * keeps rendering behind and below the floating pill.
         *
         * <p>WeChat sizes each page to stop where the docked bar used to start. Once
         * the bar floats, that band would otherwise show bare page background. The
         * content is stretched to the full height and the scrolling views get bottom
         * padding, so rows scroll through underneath the pill and the last one can
         * still clear it.
         *
         * <p>WeChat re-applies its own LayoutParams on later layout passes (that is
         * why the Contacts page kept snapping back), so each container also gets a
         * layout listener that re-stretches it whenever that happens.
         */
        private fun extendPagesToBottom(pager: ViewGroup?) {
            if (pager == null) {
                return
            }
            // The pager itself first. A page can only be stretched as far as its
            // container reaches, and WeChat sizes the pager to stop where the docked
            // bar used to start. Left short, the band the bar vacated shows the root
            // layout's own background instead of the page — the pale strip that
            // appears under the floating pill. Its parent is the FrameLayout the bar
            // was pulled out of, so this is a plain margin/height fix with no
            // positioning rules to undo.
            val pagerParent = pager.getParent() as? ViewGroup
            if (pagerParent != null) {
                stretchToBottom(pager, pagerParent.getHeight())
            }
            val target = pager.getHeight()
            for (i in 0 until pager.getChildCount()) {
                val page = pager.getChildAt(i)
                if (page is ViewGroup) {
                    // And the page itself, for the same reason: WeChat sizes each
                    // page to stop where the docked bar started, and a child can
                    // only be stretched as far as the page it sits in. Left as it
                    // is, the band the bar vacated shows the DecorView's own
                    // background through the pager — the strip under the pill.
                    dropBottomFrost(page)
                    stretchToBottom(page, target)
                    extendOnePage(page, target)
                }
            }
        }

        /**
         * Switches off the frosted band WeChat paints along the bottom of a page.
         *
         * <p>New in 8.0.72: every page is a {@code FrostedContentView} which blurs a
         * strip of its own content the height of the docked tab bar, so the bar
         * reads as frosted glass over the page behind it. Once the bar floats, that
         * strip has nothing sitting on it any more and shows up on its own — a band
         * across the bottom of the screen, lighter than the page, running the full
         * width under the pill. It is painted in {@code dispatchDraw} rather than by
         * a child view, which is why it never shows up in a view-tree dump.
         *
         * <p>Only the bottom band is dropped. The same view frosts a strip under the
         * status bar, and that one still sits behind a real bar — it is WeChat's own
         * look and none of our business.
         *
         * <p>Re-applied every frame rather than once, because setting it is not
         * final: the setter only writes the field, and WeChat re-applies the whole
         * frosted configuration (its {@code a(boolean, int, float)}) on theme and
         * layout changes, which puts the band straight back. Running on the same
         * pre-draw pass as {@link #keepNavBarClear()} means the value is right for
         * the frame about to be drawn, whenever it was last clobbered.
         *
         * <p>Resolved by method name rather than by type: the class is WeChat's own
         * and absent from QQ and from every WeChat before 8.0.72, which land on the
         * NoSuchMethod path once and are never probed again.
         */
        private fun dropBottomFrostAll() {
            val pager = sPagerRef.get()
            if (pager == null) {
                return
            }
            for (i in 0 until pager.getChildCount()) {
                dropBottomFrost(pager.getChildAt(i))
            }
        }

        /** Per-page-class cache for WeChat's optional frosted-band API. */
        private val sFrostMethods = HashMap<Class<*>, Array<Method>>()
        private val sNoFrostClasses = HashSet<Class<*>>()
        private var sFrostLogged = false

        private fun dropBottomFrost(page: View) {
            val pageClass = page.javaClass
            var methods = sFrostMethods[pageClass]
            if (methods == null && !sNoFrostClasses.contains(pageClass)) {
                try {
                    methods = arrayOf(
                            pageClass.getMethod("getBottomBlurAreaHeight"),
                            pageClass.getMethod("setBottomBlurAreaHeight", Int::class.java),
                    )
                    sFrostMethods[pageClass] = methods
                } catch (e: NoSuchMethodException) {
                    sNoFrostClasses.add(pageClass)
                } catch (t: Throwable) {
                    sNoFrostClasses.add(pageClass)
                    LiquidGlassModule.logErr("frosted band lookup", t)
                }
            }
            if (methods == null) {
                return
            }
            try {
                val h = methods[0].invoke(page)
                if (h !is Int || h == 0) {
                    return
                }
                methods[1].invoke(page, 0)
                if (!sFrostLogged) {
                    sFrostLogged = true
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "dropping the pages' " + h + "px frosted bottom band")
                }
            } catch (ignored: Throwable) {
                // Per-frame path: a broken page must not spam the log.
            }
        }

        /**
         * @param targetHeight height the page is being stretched to. Passed in
         *     rather than read off the page because the stretch above only takes
         *     effect on the next layout pass, so the page still reports the old,
         *     short height on this one.
         */
        private fun extendOnePage(pg: ViewGroup, targetHeight: Int) {
            val pageHeight = max(pg.getHeight(), targetHeight)
            if (pageHeight <= 0) {
                return
            }
            // Some pages (Contacts) reserve the bar's height as padding on the page
            // itself rather than as a child margin, which caps the content at 2434
            // no matter what its LayoutParams say. Drop it and let the scrollers
            // carry the inset instead.
            if (pg.getPaddingBottom() > 0) {
                pg.setClipToPadding(false)
                pg.setPadding(pg.getPaddingLeft(), pg.getPaddingTop(),
                        pg.getPaddingRight(), 0)
            }
            for (i in 0 until pg.getChildCount()) {
                val c = pg.getChildAt(i)
                if (c.getVisibility() != View.VISIBLE
                        || c.getHeight() < pageHeight / 2) {
                    continue
                }
                stretchToBottom(c, pageHeight)
                keepStretchedToBottom(c)
            }
            padScrollersBottom(pg, bottomReserve(pg), 0)
        }

        /** Breathing room between the last row and the pill once it is scrolled clear. */
        private const val LAST_ROW_GAP_DP = 8f

        /**
         * Room the floating bar takes up at the bottom of the screen.
         *
         * <p>Measured off the pill rather than assembled from the constants that
         * position it, so it stays right whatever the bar height, the float offset
         * or the navigation inset turn out to be.
         */
        private fun bottomReserve(anchor: View): Int {
            val host = sHostRef.get()
            if (host == null || host.getHeight() <= 0) {
                return 0
            }
            // Unscaled: the pill grows while held and eases in on reveal, and a
            // stretch that ran mid-way through either used to hand the lists a
            // padding they had to relayout for, twice.
            ViewGeom.unscaledScreenPos(host, sLoc)
            // Undo the offset followBarOffset applies while the bar slides away.
            val pillTop = sLoc[1] - host.getTranslationY() + host.getPaddingTop()
            val root = host.getRootView()
            if (root == null || root.getHeight() <= 0) {
                return 0
            }
            root.getLocationOnScreen(sLoc)
            val density = anchor.getResources().getDisplayMetrics().density
            val reserve = (sLoc[1] + root.getHeight()) - pillTop +
                    LAST_ROW_GAP_DP * density
            return if (reserve > 0f) reserve.roundToInt() else 0
        }

        private fun stretchToBottom(c: View, pageHeight: Int) {
            if (pageHeight <= 0) {
                return
            }
            val gap = pageHeight - c.getBottom()
            if (gap <= 8) {
                return // already reaches the bottom
            }
            val lp = c.getLayoutParams()
            if (lp !is ViewGroup.MarginLayoutParams) {
                return
            }
            val mlp = lp
            var changed = false
            if (mlp.bottomMargin != 0) {
                mlp.bottomMargin = 0
                changed = true
            }
            if (mlp.height >= 0) {
                mlp.height = ViewGroup.LayoutParams.MATCH_PARENT
                changed = true
            }
            if (changed) {
                c.setLayoutParams(mlp)
            }
        }

        /** Re-applies a bottom stretch when the host page restores its docked size. */
        private fun keepStretchedToBottom(c: View) {
            if (c.getTag(EXTEND_TAG_KEY) == true) {
                return
            }
            c.setTag(EXTEND_TAG_KEY, true)
            c.addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or2, ob ->
                val parent = v.getParent() as? ViewGroup
                if (parent == null) {
                    return@addOnLayoutChangeListener
                }
                dropParentBottomReserve(parent, v)
                val grand = parent.getParent() as? ViewGroup
                if (grand != null) {
                    stretchToBottom(parent, grand.getHeight())
                }
                stretchToBottom(v, max(parent.getHeight(),
                        if (grand == null) 0 else grand.getHeight()))
            }
        }

        /**
         * Removes a docked-bar reserve expressed as padding on the scroller's parent.
         *
         * <p>QQ's Dynamic page uses a full-height {@code QZoneBaseBlockContainer}
         * with 152px bottom padding, so its MATCH_PARENT feed stops at 2628px inside
         * a 2780px page. The feed gets its own scroll padding below, therefore this
         * outer reserve must be dropped just like page-level bottom padding.
         */
        private fun dropParentBottomReserve(parent: ViewGroup, child: View) {
            val gap = parent.getHeight() - child.getBottom()
            val reserve = parent.getPaddingBottom()
            val pager = sPagerRef.get()
            val pageHeight = if (pager == null) parent.getHeight() else pager.getHeight()
            if (child.getTop() > 8 || gap <= 8 || reserve <= 0
                    || abs(parent.getHeight() - pageHeight) > 8
                    || (sBarHeight > 0 && abs(gap - sBarHeight) > 8)
                    || abs(reserve - gap) > 8) {
                return
            }
            val remaining = max(0, reserve - gap)
            parent.setClipToPadding(false)
            parent.setPadding(parent.getPaddingLeft(), parent.getPaddingTop(),
                    parent.getPaddingRight(), remaining)
        }

        /**
         * Room the scrollers were last padded with, and the scrollers themselves.
         *
         * <p>Kept so the per-frame path can re-assert padding and clipping without
         * walking the tree again: the apps restore their own view state on layout
         * passes of their own, and a scroller that has quietly gone back to
         * {@code clipToPadding=true} paints its padding band as an opaque strip —
         * the white block that appears over the content partway through a scroll.
         */
        private val sPaddedScrollers = ArrayList<WeakReference<ViewGroup>>()
        // Parallel to sPaddedScrollers: last-seen first-child top per
        // scroller, so the per-frame path can tell "the list is moving"
        // without a scroll-listener dependency.
        private val sScrollPrevTops = ArrayList<Int>()
        // Uptime of the last observed scroll motion; the fold pin is only
        // allowed while the list (or its fling tail) is moving.
        private var sListScrollingMs = 0L
        private var sScrollerPad = 0
        private const val MAX_TRACKED_SCROLLERS = 16

        /** Re-asserts the scroll padding and the clipping flag on every frame. */
        private fun maintainScrollerPadding() {
            val pad = sScrollerPad
            if (pad <= 0) {
                return
            }
            for (i in 0 until sPaddedScrollers.size) {
                val v = sPaddedScrollers[i].get()
                if (v == null) {
                    continue
                }
                if (v.getClipToPadding()) {
                    v.setClipToPadding(false)
                }
                if (v.getPaddingBottom() != pad) {
                    v.setPadding(v.getPaddingLeft(), v.getPaddingTop(),
                            v.getPaddingRight(), pad)
                }
            }
        }

        private fun trackPaddedScroller(scroller: ViewGroup) {
            for (i in 0 until sPaddedScrollers.size) {
                if (sPaddedScrollers[i].get() == scroller) {
                    return
                }
            }
            if (sPaddedScrollers.size >= MAX_TRACKED_SCROLLERS) {
                sPaddedScrollers.removeAt(0)
                sScrollPrevTops.removeAt(0)
            }
            sPaddedScrollers.add(WeakReference(scroller))
            sScrollPrevTops.add(0)
        }

        /**
         * Per-frame: remember when any tracked scroller actually moved. The
         * scroll offset itself is protected; the first child's layout top
         * moves with every scroll pass and is public, so it carries the same
         * signal without reflection.
         */
        private fun trackScrollActivity() {
            val now = android.os.SystemClock.uptimeMillis()
            for (i in 0 until sPaddedScrollers.size) {
                val v = sPaddedScrollers[i].get() ?: continue
                val first = v.getChildAt(0) ?: continue
                if (i < sScrollPrevTops.size && first.top != sScrollPrevTops[i]) {
                    sScrollPrevTops[i] = first.top
                    sListScrollingMs = now
                }
            }
        }

        /**
         * Frame-level pin of the fold overlay while the list moves. WeChat
         * re-parks the overlay at the old bar top on its own passes during a
         * scroll; the throttled guard answers too late to hide the dip, so
         * inside the scroll window the pin runs from pre-draw -- after
         * WeChat's write and before the draw -- on the remembered overlay,
         * without re-walking the tree. Outside the window (fold animations)
         * the pin stays quiet and the throttle path keeps ownership.
         */
        private var sFoldPinToggle: WeakReference<View>? = null
        private var sFoldPinLastTy = 0f
        // The pin also requires the overlay to be at rest: WeChat's fold
        // expand/collapse animation moves the overlay's layout top frame by
        // frame, and pinning through that animation fights it (sink dwell
        // plus a snap at its end). A floating overlay only moves its top
        // during such an animation, so top stability is the discriminator.
        private var sFoldPinLastTop = Int.MIN_VALUE
        private var sFoldPinTopStable = 0

        /**
         * Idle-gap closer: WeChat's own passes can re-park the fold band's
         * translationY as their last act of a settle (no further draw or
         * layout follows), which would leave the band sunk until the next
         * interaction. While the host window is visible, ask the throttle
         * twice a second so a parked band converges on its own.
         */
        private val sFoldHeartbeat = android.os.Handler(android.os.Looper.getMainLooper())
        private val sFoldHeartbeatTask = object : Runnable {
            override fun run() {
                val host = sHostRef.get()
                if (host != null && host.isAttachedToWindow()
                        && host.getWindowVisibility() == View.VISIBLE) {
                    sFoldGuardThrottle.request()
                }
                sFoldHeartbeat.postDelayed(this, 500L)
            }
        }

        /**
         * Fold-animation clip window. During WeChat's expand/collapse the
         * band phase places the overlay at its natural bottom for a few
         * frames (the sink the glass pill exposes); the translationY channel
         * belongs to WeChat's animator there, so fighting it only trades the
         * dwell for jitter. Instead the window clips the band's own rendering
         * above the pill top: the band reads as sitting on the pill edge
         * while the animation runs, and the clip lifts with the convergence.
         * Window = band layout top moved within 250ms, or the band currently
         * crosses the pill top uncorrected. Restore discipline: cleared at
         * window end and in resetState.
         */
        private var sFoldClipActive = false
        private var sFoldClipLastTop = Int.MIN_VALUE
        private var sFoldClipLastMoveMs = 0L

        private fun foldClipTick() {
            val toggle = sFoldPinToggle?.get() ?: return
            if (!toggle.isAttachedToWindow()) {
                return
            }
            val top = toggle.getTop()
            if (top != sFoldClipLastTop) {
                sFoldClipLastTop = top
                sFoldClipLastMoveMs = android.os.SystemClock.uptimeMillis()
            }
            val host = sHostRef.get() ?: return
            val root = host.getRootView() as? ViewGroup ?: return
            val hostLoc = IntArray(2)
            host.getLocationOnScreen(hostLoc)
            val rootLoc = IntArray(2)
            root.getLocationOnScreen(rootLoc)
            val pillTop = hostLoc[1] + host.getPaddingTop() - rootLoc[1]
            val loc = IntArray(2)
            toggle.getLocationOnScreen(loc)
            val bottom = (loc[1] - rootLoc[1] + toggle.getHeight()).toFloat()
            val cross = bottom - pillTop
            val oldTy = toggle.translationY
            val desired = pillTop - (bottom - oldTy)
            val uncorrected = abs(oldTy - desired) > 0.5f
            // WeChat's hold phase resets translationY once at its start (it
            // overwrites per pass only while scrolling; static passes leave it
            // alone, which is why the static frames are byte-identical). The
            // 200ms throttle would let the whole hold show; answering in this
            // same pre-draw pass collapses the visible sink to one frame.
            var crossNow = cross
            if (uncorrected && cross > 0f) {
                toggle.translationY = desired
                sFoldPinLastTy = desired
                crossNow = 0f
            }
            val window = android.os.SystemClock.uptimeMillis() - sFoldClipLastMoveMs < 250L
                    || (crossNow > 0f && uncorrected)
            if (window) {
                if (cross > 0f) {
                    val h = toggle.getHeight()
                    val cut = min(cross.toInt(), h)
                    toggle.clipBounds = android.graphics.Rect(
                            0, 0, toggle.getWidth(), h - cut)
                    sFoldClipActive = true
                }
            } else if (sFoldClipActive) {
                toggle.clipBounds = null
                sFoldClipActive = false
            }
        }

        private fun pinFoldToggleDuringScroll() {
            if (android.os.SystemClock.uptimeMillis() - sListScrollingMs > 500L) {
                return
            }
            val toggle = sFoldPinToggle?.get() ?: return
            if (!toggle.isAttachedToWindow()) {
                return
            }
            if (toggle.getTop() != sFoldPinLastTop) {
                sFoldPinLastTop = toggle.getTop()
                sFoldPinTopStable = 0
                return
            }
            sFoldPinTopStable++
            if (sFoldPinTopStable < 2 || toggle.translationY == sFoldPinLastTy) {
                return
            }
            val host = sHostRef.get() ?: return
            val root = host.getRootView() ?: return
            val hostLoc = IntArray(2)
            host.getLocationOnScreen(hostLoc)
            val rootLoc = IntArray(2)
            root.getLocationOnScreen(rootLoc)
            val pillTop = hostLoc[1] + host.getPaddingTop() - rootLoc[1]
            val loc = IntArray(2)
            toggle.getLocationOnScreen(loc)
            val bottom = (loc[1] - rootLoc[1] + toggle.getHeight()).toFloat()
            val desired = pillTop - (bottom - toggle.translationY)
            if (desired != toggle.translationY) {
                toggle.translationY = desired
                sFoldPinLastTy = desired
            }
        }

        /**
         * Gives every scrolling view in the subtree room to scroll its last row clear
         * of the floating pill, with {@code clipToPadding=false} so rows still render
         * through the padded band — i.e. behind and below the pill.
         */
        private fun padScrollersBottom(root: ViewGroup, pad: Int, depth: Int) {
            if (depth > 12) {
                return
            }
            for (i in 0 until root.getChildCount()) {
                val c = root.getChildAt(i)
                // ViewPager2 is backed by a RecyclerView, but that RecyclerView is
                // only the horizontal page host. Treating it as the page scroller
                // stops the walk here and leaves QQ's real BounceScrollView several
                // levels below untouched. Pass through pager RecyclerViews and pad
                // the first actual scrolling container inside each page instead.
                if (isViewPagerRecycler(c)) {
                    padScrollersBottom(c as ViewGroup, pad, depth + 1)
                } else if (isScroller(c)) {
                    val sv = c as ViewGroup
                    // QQ's Dynamic page nests its real feed RecyclerView several
                    // containers below the page root and still measures it to the
                    // old docked bar. Its parent owns that reserve as bottom padding,
                    // so remove it before stretching the feed itself. Only touch a
                    // top-anchored scroller; title-offset lists keep their origin.
                    val parentHeight = root.getHeight()
                    if (c.getTop() <= 8 && parentHeight - c.getBottom() > 8) {
                        dropParentBottomReserve(root, c)
                        stretchToBottom(c, parentHeight)
                        keepStretchedToBottom(c)
                    }
                    // clipToPadding is re-asserted even when the amount already
                    // matches: WeChat turns it back on, and with it on the padded
                    // band goes blank instead of showing rows through the glass.
                    if (sv.getClipToPadding()) {
                        sv.setClipToPadding(false)
                    }
                    if (sv.getPaddingBottom() != pad) {
                        sv.setPadding(sv.getPaddingLeft(), sv.getPaddingTop(),
                                sv.getPaddingRight(), pad)
                    }
                    if (pad > 0) {
                        sScrollerPad = pad
                        trackPaddedScroller(sv)
                    }
                } else if (c is ViewGroup) {
                    padScrollersBottom(c, pad, depth + 1)
                }
            }
        }

        /** The RecyclerView used internally by ViewPager2 scrolls between pages. */
        private fun isViewPagerRecycler(v: View): Boolean {
            if (v !is ViewGroup) {
                return false
            }
            var k: Class<*>? = v.javaClass
            while (k != null) {
                if ("androidx.viewpager2.widget.ViewPager2\$RecyclerViewImpl" == k.name) {
                    return true
                }
                k = k.superclass
            }
            return false
        }

        /**
         * Recognises scrolling containers without compile-time access to androidx,
         * walking the superclass chain so WeChat's own subclasses match too.
         */
        private fun isScroller(v: View): Boolean {
            if (v !is ViewGroup) {
                return false
            }
            if (v is android.widget.ScrollView
                    || v is android.widget.AbsListView) {
                return true
            }
            var k: Class<*>? = v.javaClass
            while (k != null) {
                val n = k.name
                if ("androidx.recyclerview.widget.RecyclerView" == n
                        || "androidx.core.widget.NestedScrollView" == n) {
                    return true
                }
                k = k.superclass
            }
            return false
        }

        /** Lets the droplet's overflow escape every ancestor up to the content view. */
        private fun unclipAncestors(from: ViewGroup) {
            var v: ViewGroup? = from
            var i = 0
            while (i < 12 && v != null) {
                v.setClipChildren(false)
                v.setClipToPadding(false)
                if (v.getId() == android.R.id.content) {
                    return
                }
                val p = v.getParent()
                v = p as? ViewGroup
                i++
            }
        }

        /** Saved host translation while QQ's title-less layout is active. */
        private const val ICON_ONLY_TRANSLATION_TAG_KEY = 0x7F5A0003

        /** Saved label vertical anchor while QQ's top-anchored label pass is active. */
        private const val QQ_LABEL_ANCHOR_TAG_KEY = 0x7F5A0004

        /**
         * Finds QQ's real tab title, excluding unread badges.
         *
         * <p>QAuxiliary's "hide bottom tab title" hook does not clear the text or
         * hide the view. It leaves QQ's {@code QUIBlendTextView} visible and sets
         * both LayoutParams dimensions to zero. QQ also tags that TextView with its
         * original title, which is the strongest discriminator from badge views;
         * the class/background fallback keeps this working if that implementation
         * detail changes in a later build.
         */
        private fun findTabTitle(v: View): android.widget.TextView? {
            if (v is android.widget.TextView) {
                val text = v
                val value = text.getText()
                val name = v.javaClass.getName()
                val nonEmpty = value != null && value.toString().trim().length > 0
                val badge = name.contains("Badge") || name.contains("RedTouch")
                val tag = v.getTag()
                if (nonEmpty && !badge
                        && (tag is CharSequence
                        || name.contains("BlendTextView")
                        || v.getBackground() == null)) {
                    return text
                }
            }
            if (v is ViewGroup) {
                val group = v
                for (i in 0 until group.getChildCount()) {
                    val found = findTabTitle(group.getChildAt(i))
                    if (found != null) {
                        return found
                    }
                }
            }
            return null
        }

        /** Whether a title still occupies a real slot in its tab. */
        private fun hasUsableTabTitle(tab: View): Boolean {
            val title = findTabTitle(tab)
            if (title == null || title.getVisibility() != View.VISIBLE) {
                return false
            }
            val lp = title.getLayoutParams()
            return lp == null || (lp.width != 0 && lp.height != 0)
        }

        /**
         * The spec size for the hosts' native tab labels, in sp.
         *
         * <p>Glasmio's navigation label style is 10.sp (GlassBottomBar.kt:
         * 252-258). Both hosts ship their labels one step larger natively —
         * measured 43px, about 10.75-11sp at 640dpi — and the droplet lens
         * magnifies the recorded bar 1.16 while pressed, which lands the
         * magnified label near 12.5sp, visibly larger than the demo's own.
         * At the spec size the magnified label measures about 11.6sp, level
         * with the demo. sp, not px, so the user's font scale still applies.
         */
        private const val TAB_LABEL_SIZE_SP = 10f

        /**
         * Sets every visible tab label in the row to the spec size.
         *
         * <p>Both hosts' labels are ordinary TextViews — WeChat's is the icon
         * column's lower child, QQ's the QUIBlendTextView each tab carries —
         * so setTextSize is safe on both; neither draws its label by hand.
         * A candidate is recognised the way the theme probe recognises a
         * label: visible, carrying text, and not an unread badge — badges
         * paint a background drawable while plain labels do not, badge-named
         * classes are rejected outright, and a view the host tagged with its
         * title (QQ's labels) counts even when the skin engine gives it a
         * background.
         *
         * <p>The hosts own these views and can re-apply their own size at any
         * time, so the pass re-runs on every selection change and after the
         * QQ topology refresh rebinds the row; the size compare keeps a
         * converged bar from requesting layout. A label the spec size never
         * reached would otherwise be magnified by the lens at the stock size.
         */
        private fun applySpecTabLabelSize(tabRow: ViewGroup?) {
            if (tabRow == null) {
                return
            }
            val targetPx = TAB_LABEL_SIZE_SP *
                    tabRow.getResources().getDisplayMetrics().scaledDensity
            for (i in 0 until tabRow.getChildCount()) {
                val tab = tabRow.getChildAt(i)
                if (tab.getVisibility() != View.GONE) {
                    resizeTabLabels(tab, targetPx)
                }
            }
        }

        /** Resizes every label candidate under {@code v}, depth first. */
        private fun resizeTabLabels(v: View, targetPx: Float) {
            if (v is android.widget.TextView && isTabLabelCandidate(v)) {
                if (abs(v.getTextSize() - targetPx) >= 0.5f) {
                    val before = v.getTextSize()
                    v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,
                            TAB_LABEL_SIZE_SP)
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "tab label resized to spec: " + v.javaClass.getName()
                                    + " " + before + "px -> " + targetPx + "px")
                }
            }
            if (v is ViewGroup) {
                val group = v
                for (i in 0 until group.getChildCount()) {
                    resizeTabLabels(group.getChildAt(i), targetPx)
                }
            }
        }

        /** Whether {@code v} is a tab label rather than a badge or a red dot. */
        private fun isTabLabelCandidate(v: android.widget.TextView): Boolean {
            val name = v.javaClass.getName()
            val text = v.getText()
            return v.getVisibility() == View.VISIBLE
                    && text != null && text.toString().trim().length > 0
                    && !name.contains("Badge") && !name.contains("RedTouch")
                    && (v.getBackground() == null
                    || v.getTag() is CharSequence
                    || name.contains("BlendTextView"))
        }

        /** Finds the app-owned icon view inside one tab. */
        private fun findTabIcon(v: View): View? {
            val app = LiquidGlassModule.app()
            if (app != null && app.isTabIconClass(v.javaClass.getName())) {
                return v
            }
            if (v is ViewGroup) {
                val group = v
                for (i in 0 until group.getChildCount()) {
                    val found = findTabIcon(group.getChildAt(i))
                    if (found != null) {
                        return found
                    }
                }
            }
            return null
        }

        /**
         * True when QQ still has icon views but none of its tabs has a usable title.
         * Restricting this to QQ avoids treating WeChat's transient construction
         * frames as a deliberate icon-only layout.
         */
        private fun isQqIconOnlyRow(tabRow: ViewGroup?): Boolean {
            if (LiquidGlassModule.app() != HostApp.QQ || tabRow == null) {
                return false
            }
            var icons = 0
            var titles = 0
            for (i in 0 until tabRow.getChildCount()) {
                val tab = tabRow.getChildAt(i)
                if (tab.getVisibility() == View.GONE || findTabIcon(tab) == null) {
                    continue
                }
                icons++
                if (hasUsableTabTitle(tab)) {
                    titles++
                }
            }
            return icons > 0 && titles == 0
        }

        /** Adds or removes one reversible vertical offset from an app-owned view. */
        private fun setIconOnlyTranslation(v: View, iconOnly: Boolean, offset: Float) {
            val saved = v.getTag(ICON_ONLY_TRANSLATION_TAG_KEY)
            if (iconOnly) {
                val base: Float
                if (saved is Float) {
                    base = saved
                } else {
                    base = v.getTranslationY()
                    v.setTag(ICON_ONLY_TRANSLATION_TAG_KEY, base)
                }
                val desired = base + offset
                if (abs(v.getTranslationY() - desired) > 0.5f) {
                    v.setTranslationY(desired)
                }
            } else if (saved is Float) {
                v.setTranslationY(saved)
                v.setTag(ICON_ONLY_TRANSLATION_TAG_KEY, null)
            }
        }

        /** Moves QQ's icon and its unread badge together into the vacated title slot. */
        private fun alignQqIconOnlyContent(v: View, iconOnly: Boolean, offset: Float) {
            val name = v.javaClass.getName()
            val app = LiquidGlassModule.app()
            if ((app != null && app.isTabIconClass(name))
                    || name.contains("Badge")) {
                setIconOnlyTranslation(v, iconOnly, offset)
            }
            if (v is ViewGroup) {
                val group = v
                for (i in 0 until group.getChildCount()) {
                    alignQqIconOnlyContent(group.getChildAt(i), iconOnly, offset)
                }
            }
        }

        /**
         * QQ draws its 29dp icon below 5dp top padding in a 54dp tab. With the title
         * removed, 7.5dp is the exact shift from that icon centre to the tab centre.
         *
         * <p>Only the actual icon and QUIBadge move. Several tabs wrap their content
         * in a full-size TianshuRedTouch; moving that wrapper as well as its children
         * applies the offset twice and makes those tabs visibly lower than the first.
         */
        private fun applyQqIconOnlyAlignment(
                tabRow: ViewGroup, iconOnly: Boolean, density: Float) {
            val offset = density * 7.5f
            for (i in 0 until tabRow.getChildCount()) {
                val tab = tabRow.getChildAt(i)
                if (tab.getVisibility() != View.GONE) {
                    alignQqIconOnlyContent(tab, iconOnly, offset)
                }
            }
        }

        /**
         * Label size and vertical anchor as one treatment.
         *
         * <p>The two always travel together — initial install, topology
         * rebind and every selection change replay both — because the
         * anchor is what keeps the icon-label distance constant once the
         * size pass has changed how tall the label is. Splitting them
         * would let one replay without the other and reopen the gap.
         */
        private fun applySpecTabLabelTreatment(tabRow: ViewGroup?) {
            applySpecTabLabelSize(tabRow)
            applyQqLabelTopAnchor(tabRow)
        }

        /**
         * Re-anchors QQ's tab labels from the column bottom to a fixed
         * depth below the icon, so the icon-label distance stops tracking
         * the label height. See [QqTabLabelAnchor] for the geometry, the
         * conversion and why the depth is a dp figure.
         *
         * <p>QQ-only by construction: WeChat already stacks its icon and
         * label contiguously, so its labels are never touched. An
         * icon-only row is skipped as well — there the title carries
         * zeroed dimensions and there is nothing to anchor.
         */
        private fun applyQqLabelTopAnchor(tabRow: ViewGroup?) {
            if (tabRow == null) {
                return
            }
            if (LiquidGlassModule.app() != HostApp.QQ) {
                return
            }
            if (isQqIconOnlyRow(tabRow)) {
                return
            }
            val density = tabRow.getResources().getDisplayMetrics().density
            val anchorPx = QqTabLabelAnchor.anchorPx(density)
            for (i in 0 until tabRow.getChildCount()) {
                val tab = tabRow.getChildAt(i)
                if (tab.getVisibility() != View.GONE) {
                    anchorQqTabLabel(tab, anchorPx)
                }
            }
        }

        /**
         * Converts one tab's label to the top anchor, or leaves it exactly
         * as the host shaped it.
         *
         * <p>The original anchor state is snapshotted into the view tag on
         * the first conversion, so the pass is reversible and never
         * re-saves over its own output. A label that is not bottom-anchored
         * — an anchoring this pass does not understand — is left alone, and
         * a converged label costs one read and no layout request.
         */
        private fun anchorQqTabLabel(tab: View, anchorPx: Int) {
            val title = findTabTitle(tab)
            if (title == null || !hasUsableTabTitle(tab)) {
                // The icon-only state zeroes the title's dimensions;
                // there is no live label to anchor.
                return
            }
            val lp = title.getLayoutParams()
                    as? android.widget.RelativeLayout.LayoutParams ?: return
            if (title.getTag(QQ_LABEL_ANCHOR_TAG_KEY) == null) {
                if (!QqTabLabelAnchor.isBottomAnchored(lp)) {
                    return
                }
                title.setTag(QQ_LABEL_ANCHOR_TAG_KEY, QqTabLabelAnchor.Snapshot(lp))
            }
            if (QqTabLabelAnchor.convertToTopAnchor(lp, anchorPx)) {
                title.setLayoutParams(lp)
                title.requestLayout()
            }
        }

        /** Puts every converted label back on the anchor the host gave it. */
        private fun restoreQqLabelTopAnchor(tabRow: ViewGroup) {
            for (i in 0 until tabRow.getChildCount()) {
                val tab = tabRow.getChildAt(i)
                if (tab.getVisibility() == View.GONE) {
                    continue
                }
                val title = findTabTitle(tab) ?: continue
                val saved = title.getTag(QQ_LABEL_ANCHOR_TAG_KEY)
                        as? QqTabLabelAnchor.Snapshot ?: continue
                val lp = title.getLayoutParams()
                        as? android.widget.RelativeLayout.LayoutParams ?: continue
                saved.restore(lp)
                title.setTag(QQ_LABEL_ANCHOR_TAG_KEY, null)
                title.setLayoutParams(lp)
                title.requestLayout()
            }
        }

        /**
         * Width of the widest visible leaf inside a tab column.
         *
         * <p>Measuring the column with an UNSPECIFIED spec is not dependable on its
         * own. WeChat's tab is a RelativeLayout wrapping a chain of MATCH_PARENT
         * children, and a MATCH_PARENT child under an unspecified parent resolves to
         * an UNSPECIFIED spec of size zero — so what comes back is whatever that
         * chain collapses to rather than the label's own width, and the pill ends up
         * hugging a value several times too small. The row is already laid out by the
         * time this runs and its leaves — the icon and the label — carry their real
         * widths, so they are read straight off instead.
         *
         * <p>Only visible leaves count: the unread badge and the red dot sit at
         * INVISIBLE rather than GONE, so they are still laid out, and they are wide
         * enough to stretch the column if allowed to.
         */
        private fun leafContentWidth(v: View): Int {
            if (v.getVisibility() != View.VISIBLE) {
                return 0
            }
            if (v is ViewGroup) {
                val g = v
                var widest = 0
                for (i in 0 until g.getChildCount()) {
                    widest = max(widest, leafContentWidth(g.getChildAt(i)))
                }
                return widest
            }
            // A MATCH_PARENT leaf is only ever as wide as the column it was handed,
            // so it says nothing about what is drawn inside it. QQ's icon is one —
            // it fills the whole 305px column while the glyph in it is about 55px —
            // and counting it would size every column to the screen quarter it
            // already had, which is the opposite of hugging the content.
            val lp = v.getLayoutParams()
            if (lp != null && lp.width == ViewGroup.LayoutParams.MATCH_PARENT) {
                return 0
            }
            return v.getWidth()
        }

        /**
         * Keeps the glass and shadow travelling with WeChat's own bar.
         *
         * <p>WeChat slides the bar out of the way with {@code translationY} — that is
         * how it gets out of the way for the mini-program panel — and fades it with
         * alpha. Since only the bar itself was reparented into the host, those
         * properties would otherwise move the tabs while the glass and its shadow
         * stayed put. Mirroring them onto our own layers keeps the pill whole, and
         * reading rather than overwriting them leaves WeChat's animator alone.
         */
        /**
         * How much further than WeChat the bar has to travel to leave the screen,
         * as a fraction of WeChat's own travel. Zero once the pill already clears.
         */
        private fun hideShortfall(host: LiquidGlassHostLayout, tabView: View): Float {
            val travel = tabView.getHeight()
            if (travel <= 0f) {
                return 0f
            }
            host.getLocationOnScreen(sLoc)
            // Undo the offset this very method applied, so the reference stays put.
            val pillTop = sLoc[1] - host.getTranslationY() + host.getPaddingTop()
            val root = host.getRootView()
            if (root == null || root.getHeight() <= 0) {
                return 0f
            }
            root.getLocationOnScreen(sLoc)
            val need = sLoc[1] + root.getHeight() - pillTop
            return max(0f, need / travel - 1f)
        }

        private fun followBarOffset(host: LiquidGlassHostLayout) {
            val tabView = sTabViewRef.get()
            if (tabView == null) {
                return
            }
            // Both apps repaint the bar's own background when the theme changes —
            // QQ through its skin engine, which hands the bar a fresh opaque
            // drawable and would bury the glass under it. Nothing announces that,
            // so it is re-checked here; the common case is a null field read.
            if (tabView.getBackground() != null) {
                stripSolidBackgrounds(tabView)
            }
            val ty = tabView.getTranslationY()
            val alpha = tabView.getAlpha()
            val gone = tabView.getVisibility() != View.VISIBLE

            // WeChat slides its bar down by exactly its own height, which was enough
            // to clear the bottom of the screen when the bar sat flush against it.
            // The pill floats above that, so the same travel leaves a slice of it
            // still showing when WeChat gives up and hides the bar outright — it
            // vanishes mid-slide. The shortfall is added to the host rather than to
            // the glass: the tab icons are carried by WeChat's own translation, and
            // moving the glass alone would slide it out from under them.
            // Only worth computing while the bar is actually moving.
            host.setTranslationY(if (ty == 0f) 0f else hideShortfall(host, tabView) * ty)

            // The glass and droplet layers are plain views as far as the platform
            // is concerned — they happen to host Compose content — so sliding and
            // fading them is the same View transform it always was. The Glasmio
            // drop shadow rides the pill layer and follows along for free.
            val glass = sGlassRef.get()
            if (glass != null) {
                if (glass.getTranslationY() != ty) {
                    glass.setTranslationY(ty)
                }
                glass.setAlpha(if (gone) 0f else alpha)
            }
            val droplet = sDropletRef.get()
            if (droplet != null) {
                if (droplet.getTranslationY() != ty) {
                    droplet.setTranslationY(ty)
                }
                droplet.setAlpha(if (gone) 0f else alpha)
            }
        }

        /**
         * Whether the stock bar has left the screen in the host app's own
         * exit (mini-program panel): WeChat slides it out with translationY,
         * fades it with alpha, or hides it outright. The glass and droplet
         * layers mirror those transforms and go invisible with them, but the
         * host view itself stays VISIBLE and touchable -- its shifted bounds
         * still cover part of the bar's old slot, so taps on the mini-program
         * page would run bar gestures on an invisible bar (ghost animation,
         * no tab switch). The host layout asks this before touching anything.
         */
        internal fun isBarHidden(): Boolean {
            val tabView = sTabViewRef.get() ?: return false
            if (tabView.getVisibility() != View.VISIBLE) {
                return true
            }
            if (tabView.getAlpha() <= 0.01f) {
                return true
            }
            val h = tabView.getHeight()
            return h > 0 && tabView.getTranslationY() >= h
        }

        /** Puts a layer back to GONE if the app re-showed it; reports once. */
        private fun holdHidden(v: View?, report: Boolean) {
            if (v == null || v.getVisibility() == View.GONE) {
                return
            }
            v.setVisibility(View.GONE)
            if (report && !sBlurRelit) {
                sBlurRelit = true
                LiquidGlassModule.log(android.util.Log.INFO,
                        "the app re-lit its own blur layer; holding it hidden")
            }
        }

        /**
         * Keeps QQ's docked-bar chrome hidden even when a skin refresh replaces it.
         *
         * <p>Day/night switches can build the replacement blur wrapper as GONE and
         * make it visible only after our install pass. Remembering only the layer
         * that happened to be visible during install therefore loses the new
         * wrapper. Re-scan the small sibling list before every draw so both a
         * re-shown instance and a replacement instance are caught before rendering.
         */
        private fun holdOwnBarChromeHidden(host: LiquidGlassHostLayout) {
            val rawParent = host.getParent()
            val app = LiquidGlassModule.app()
            if (rawParent is ViewGroup
                    && app != null && app.hiddenSiblings.size > 0) {
                val parent = rawParent
                val tabView = sTabViewRef.get()
                for (i in 0 until parent.getChildCount()) {
                    val c = parent.getChildAt(i)
                    if (c != tabView && app.isHiddenSibling(c.javaClass.getName())) {
                        sBlurLayerRef = WeakReference(c)
                        holdHidden(c, true)
                    }
                }
            } else {
                holdHidden(sBlurLayerRef.get(), true)
            }
            holdHidden(sHairlineRef.get(), false)
        }

        /**
         * Tracks the selected tab and the visible pager page once per frame.
         *
         * <p>Both have to be polled rather than hooked: {@code setTo(int)} does not
         * fire on tab taps, and the pager scrolls between fixed child offsets instead
         * of restacking them, so nothing notifies us when the page under the glass
         * changes.
         */
        /**
         * Holds the navigation bar transparent.
         *
         * <p>WeChat's chat screen opens inside LauncherUI and paints the navigation
         * bar opaque on its way in, then leaves it that way — which puts a solid
         * strip back over the content the pill floats above. Nothing tells us when
         * that happens (no Activity change, no relayout), so it is simply checked
         * whenever the bar draws; the read is a field access and the write only
         * happens when WeChat has actually changed it.
         */
        private var sNavBgRef: WeakReference<View> = WeakReference(null)
        private var sNavBgId = -1

        /** The DecorView's navigation-bar backdrop, looked up by its framework id. */
        private fun navBarBackground(decor: View): View? {
            var v = sNavBgRef.get()
            if (v != null && v.getParent() != null
                    && v.getRootView() == decor.getRootView()) {
                return v
            }
            if (sNavBgId == -1) {
                sNavBgId = decor.getResources().getIdentifier(
                        "navigationBarBackground", "id", "android")
            }
            if (sNavBgId == 0) {
                return null
            }
            v = decor.findViewById<View>(sNavBgId)
            sNavBgRef = WeakReference(v)
            return v
        }

        /**
         * Keeps the navigation bar from covering the content.
         *
         * <p>WeChat's chat screen opens inside LauncherUI — no Activity change, no
         * window focus change — and paints the navigation bar opaque on its way in,
         * leaving it that way on the way out. That is the strip that reappears at
         * the bottom: the system bar drawn over content that already reaches the
         * edge, not a layout gap.
         *
         * <p>Setting the colour back is no use here. On HyperOS the value reads
         * straight back as WeChat's, so the write never lands. The bar's backdrop is
         * an ordinary View inside the DecorView though, and hiding that is entirely
         * ours to do — and it holds, because the DecorView has to run a draw pass to
         * show it again, and this runs first in every one of them.
         */
        private fun keepNavBarClear() {
            val a = sActivityRef.get()
            if (a == null) {
                return
            }
            val decor = a.getWindow().getDecorView()
            val navBg = navBarBackground(decor)
            if (navBg != null && navBg.getVisibility() != View.GONE) {
                navBg.setVisibility(View.GONE)
            }
            // Checked separately: losing this flag shrinks the window back above the
            // gesture bar, which is a real gap rather than something drawn over.
            val vis = decor.getSystemUiVisibility()
            if ((vis and View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION) == 0) {
                decor.setSystemUiVisibility(
                        vis or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
            }
        }

        /**
         * Cheap fingerprint of the row topology and title layout mode.
         *
         * <p>Measured geometry is deliberately excluded because it changes on every
         * layout. LayoutParams identity and the equal-weight bit are retained: QQ's
         * Material bar can reuse the same TabViews while replacing their content or
         * restoring {@code width=0, weight=1}, and either transition must re-hug the
         * existing row.
         */
        private fun tabStructureSignature(tabRow: ViewGroup?): Int {
            if (tabRow == null) {
                return 0
            }
            var signature = System.identityHashCode(tabRow)
            signature = signature * 31 + tabRow.getVisibility()
            signature = signature * 31 + tabRow.getChildCount()
            signature = signature * 31 + (if (isQqIconOnlyRow(tabRow)) 1 else 0)
            for (i in 0 until tabRow.getChildCount()) {
                val tab = tabRow.getChildAt(i)
                signature = signature * 31 + System.identityHashCode(tab)
                signature = signature * 31 + tab.getVisibility()
                val lp = tab.getLayoutParams()
                signature = signature * 31 + System.identityHashCode(lp)
                var equalWeight = lp != null && lp.width == 0
                if (lp is android.widget.LinearLayout.LayoutParams) {
                    equalWeight = equalWeight or (lp.weight != 0f)
                }
                signature = signature * 31 + (if (equalWeight) 1 else 0)
                if (tab is ViewGroup) {
                    val group = tab
                    signature = signature * 31 + group.getChildCount()
                    for (j in 0 until group.getChildCount()) {
                        val child = group.getChildAt(j)
                        signature = signature * 31 + System.identityHashCode(child)
                        signature = signature * 31 + child.getVisibility()
                    }
                }
            }
            return signature
        }

        /**
         * Watches QQ's runtime-configurable tabs without measuring on every frame.
         *
         * <p>The actual repair is posted out of pre-draw: it changes LayoutParams and
         * must be allowed to trigger a clean layout pass. Returning {@code true}
         * tells the selection watcher to wait until the new row is rebound.
         */
        private fun scheduleTabStructureRefreshIfNeeded(
                host: LiquidGlassHostLayout): Boolean {
            val tabView = sTabViewRef.get()
            if (tabView !is ViewGroup) {
                return false
            }
            val current = TabBarBridge.findTabRow(tabView)
            if (current == null || current.getVisibility() != View.VISIBLE
                    || TabBarBridge.tabCount(current) == 0) {
                // QQ briefly detaches/empties Material's indicator while applying
                // the setting. Keep the old binding untouched and retry next frame
                // — but not indefinitely: a row that never comes back would
                // otherwise hold this method's `true` forever, and with it the
                // selection watcher and the droplet.
                val bound = sTabRowRef.get()
                val boundUsable = bound != null && bound.isAttachedToWindow()
                        && bound.getVisibility() == View.VISIBLE
                        && TabBarBridge.tabCount(bound) > 0
                if (boundUsable) {
                    sTabRowEmptySinceMs = 0L
                    return true
                }
                val now = android.os.SystemClock.uptimeMillis()
                if (sTabRowEmptySinceMs == 0L) {
                    sTabRowEmptySinceMs = now
                }
                return now - sTabRowEmptySinceMs < TAB_ROW_EMPTY_GIVE_UP_MS
            }
            sTabRowEmptySinceMs = 0L
            if (sTabStructureRefreshPosted) {
                return true
            }
            val signature = tabStructureSignature(current)
            if (current == sTabRowRef.get() && signature == sTabStructureSignature) {
                return false
            }
            sTabStructureRefreshPosted = true
            host.post { refreshTabStructure(host) }
            return true
        }

        /**
         * Applies the Glasmio portrait bottom-bar geometry to a live host.
         *
         * <p>The capsule spans the screen width minus the 20dp side margins
         * ({@code GlasmioAdaptiveNavigationDefaults.PortraitLayoutSideMargin});
         * tabs are weighted to equal per-tab widths and start 4dp inside the
         * capsule edge ({@code NavigationBarContentInset}). The host is inflated
         * by the shadow padding on every side so the capsule lands on the margin.
         * Shared by the initial install and the QQ topology refresh so both host
         * apps end up with byte-identical bar geometry.
         */
        private fun applyGlasmioBarGeometry(host: LiquidGlassHostLayout,
                tabRow: ViewGroup, density: Float) {
            val shadowPad = host.shadowPad()
            val sideMarginPx = (density * 20f).roundToInt()
            val displayW = host.getResources().getDisplayMetrics().widthPixels
            val hostWidth = displayW - sideMarginPx * 2 + shadowPad * 2

            val hostLp = host.getLayoutParams()
            if (hostLp != null && hostLp.width != hostWidth) {
                hostLp.width = hostWidth
                host.setLayoutParams(hostLp)
            }

            val innerW = hostWidth - shadowPad * 2
            var visibleTabs = 0
            for (i in 0 until tabRow.getChildCount()) {
                if (tabRow.getChildAt(i).getVisibility() != View.GONE) {
                    visibleTabs++
                }
            }
            if (visibleTabs <= 0) {
                return
            }
            val contentInset = (density * 4f).roundToInt()
            val perTab = (innerW - contentInset * 2) / visibleTabs
            tabRow.setPadding(contentInset, 0, contentInset, 0)
            for (i in 0 until tabRow.getChildCount()) {
                val c = tabRow.getChildAt(i)
                if (c.getVisibility() == View.GONE) {
                    continue
                }
                val clp = c.getLayoutParams()
                if (clp != null) {
                    clp.width = perTab
                    c.setLayoutParams(clp)
                }
            }
            tabRow.requestLayout()
        }

        /** Re-hugs and rebinds a bottom bar after its tab topology changes. */
        private fun refreshTabStructure(host: LiquidGlassHostLayout) {
            try {
                if (host != sHostRef.get() || host.getParent() == null) {
                    return
                }
                val tabView = sTabViewRef.get()
                if (tabView !is ViewGroup) {
                    return
                }
                val tabRow = TabBarBridge.findTabRow(tabView)
                if (tabRow == null || tabRow.getVisibility() != View.VISIBLE
                        || TabBarBridge.tabCount(tabRow) == 0) {
                    return
                }

                // Newly created Material TabViews bring QQ's own backgrounds and
                // equal-weight widths and docked height back with them. Apply the
                // same treatment as the initial install, then resize the already-live
                // host around the row.
                stripSolidBackgrounds(tabView)
                disableTabWidgetStrips(tabView)
                dropNavReserve(tabView)
                val tabLp = tabView.getLayoutParams()
                if (tabLp != null && sBarHeight > 0 && tabLp.height != sBarHeight) {
                    tabLp.height = sBarHeight
                    tabView.setLayoutParams(tabLp)
                }
                val density = host.getResources().getDisplayMetrics().density
                applyGlasmioBarGeometry(host, tabRow, density)
                val lp = host.getLayoutParams()

                sTabRowRef = WeakReference(tabRow)
                sTabStructureSignature = tabStructureSignature(tabRow)
                // The hidden lens source copy re-captures the fresh row: bump its
                // draw tick so the recording re-binds instead of replaying a stale
                // capture (spec GlassBottomBar.kt:1108-1122 replay rebinding).
                sOverlayState?.let { st -> st.tabRowEpoch.value += 1f }
                sDrag?.setTabRow(tabRow)

                // The next pre-draw runs after the requested layout and snaps the
                // droplet to the selected tab using the new geometry.
                sLastIndex = -1
                tabRow.requestLayout()
                tabView.requestLayout()
                host.requestLayout()
                LiquidGlassModule.log(android.util.Log.INFO,
                        "tab structure rebound: row=" + tabRow.javaClass.getName()
                                + " children=" + tabRow.getChildCount()
                                + " hostWidth=" + (if (lp == null) 0 else lp.width)
                                + " barHeight=" + sBarHeight)
                // Fresh Material TabViews carry their own label size and
                // anchor with them; re-apply the spec treatment the way
                // the initial install does, in its own guard so a refusal
                // cannot cost the rebind.
                try {
                    applySpecTabLabelTreatment(tabRow)
                } catch (t: Throwable) {
                    LiquidGlassModule.logErr("spec tab label treatment not re-applied", t)
                }
            } catch (t: Throwable) {
                LiquidGlassModule.logErr("tab structure refresh failed", t)
            } finally {
                sTabStructureRefreshPosted = false
            }
        }

        /**
         * QQ's skin refresh restores the docked bar's navigation padding without
         * rebuilding the tab row. Topology fingerprints deliberately ignore
         * geometry, so hold this small invariant separately on the pre-draw path.
         */
        private fun restoreBarContentHeight(host: LiquidGlassHostLayout): Boolean {
            val tabView = sTabViewRef.get()
            if (tabView == null) {
                return false
            }
            var changed = dropNavReserve(tabView) > 0
            val lp = tabView.getLayoutParams()
            if (lp != null && sBarHeight > 0 && lp.height != sBarHeight) {
                lp.height = sBarHeight
                tabView.setLayoutParams(lp)
                changed = true
            }
            if (changed) {
                tabView.requestLayout()
                host.requestLayout()
                LiquidGlassModule.log(android.util.Log.INFO,
                        "bar content height restored after host relayout: "
                                + sBarHeight)
            }
            return changed
        }

        private fun installSelectionWatcher(host: LiquidGlassHostLayout) {
            host.getViewTreeObserver().addOnPreDrawListener {
                if (host != sHostRef.get() || !host.isAttachedToWindow()) {
                    return@addOnPreDrawListener true
                }
                // Fold guard upkeep requests the throttle before any of the
                // maintenance below: a busy frame returns early here, and
                // scrolling returns early every frame, which would otherwise
                // silence the guard for the whole scroll. While the list
                // moves, the frame-level pin answers WeChat's re-parks in
                // this same pass, before the draw.
                sFoldGuardThrottle.request()
                trackScrollActivity()
                pinFoldToggleDuringScroll()
                foldClipTick()
                // First, and on its own: anything below must not be able to stop the
                // navigation bar being held clear.
                try {
                    keepNavBarClear()
                    dropBottomFrostAll()
                    holdOwnBarChromeHidden(host)
                } catch (t: Throwable) {
                    // Once only: this sits on a per-frame path.
                    if (!sKeepFailed) {
                        sKeepFailed = true
                        LiquidGlassModule.logErr("keepNavBarClear failed", t)
                    }
                }
                try {
                    if (restoreBarContentHeight(host)) {
                        return@addOnPreDrawListener true
                    }
                    followBarOffset(host)
                    if (scheduleTabStructureRefreshIfNeeded(host)) {
                        return@addOnPreDrawListener true
                    }
                    // Kept honest per frame: both apps undo parts of the page
                    // surgery on layout passes of their own, and a scroller that
                    // has gone back to clipping its padding paints an opaque band
                    // over the content it is scrolling.
                    maintainScrollerPadding()
                    sPageExtent.request()
                    maintainDropletGeometry()
                    val tabRow = sTabRowRef.get()
                    val sel = visibleTabSelection(tabRow)
                    if (sel >= 0 && sel != sLastIndex) {
                        val first = sLastIndex < 0
                        sLastIndex = sel
                        syncDropletSize(sel)
                        if (sDrag != null) {
                            // Programmatic switches animate the same way as
                            // drags: press, travel, release.
                            sDrag!!.animateToIndex(sel, first)
                        }
                        val pgr = sPagerRef.get()
                        if (pgr != null) {
                            pgr.post { extendPagesToBottom(pgr) }
                        }
                        // The hosts own these TextViews and may re-apply
                        // their own size and anchor between switches; the
                        // passes are converged-guarded, so a stable bar
                        // costs one walk of the row and nothing else.
                        applySpecTabLabelTreatment(tabRow)
                    }
                } catch (ignored: Throwable) {
                }
                true
            }
        }

        /**
         * How long a page/bar disagreement has to last before the page is believed:
         * long enough that the ordinary lag between a page scroll and the bar's own
         * selection never reaches it.
         */
        private const val PAGE_BAR_SETTLE_MS = 250L
        /** Uptime at which the current disagreement began, or 0 while they agree. */
        private var sPageBarDisagreeSinceMs = 0L
        private var sPageWonLogged = false
        /** Draws the frame that settles a disagreement, in case nothing else would. */
        private val sPageBarSettle: Runnable = Runnable {
            val host = sHostRef.get()
            if (host != null && sPageBarDisagreeSinceMs != 0L) {
                host.invalidate()
            }
        }

        /**
         * Selected slot, with the page actually on screen given the last word.
         *
         * <p>Both apps occasionally leave the bar behind the pager. The reported
         * case is WeChat's wallet: coming back from it the pager is on the chat
         * list while the tab views still hold 我, so a droplet that only ever reads
         * the bar highlights a page nobody is looking at (#9). The page wins, but
         * only once the disagreement has held for a while, so a bar that is merely
         * a step behind still drives the animation.
         *
         * <p>Timed on the clock, not counted in frames: frames stop coming once the
         * screen settles, and the wallet case settles right there.
         */
        private fun visibleTabSelection(tabRow: ViewGroup?): Int {
            val selected = TabBarBridge.selectedIndex(tabRow)
            val page = TabBarBridge.pageSlot(sPagerRef.get(), tabRow)
            val host = sHostRef.get()
            if (page < 0 || page == selected) {
                if (sPageBarDisagreeSinceMs != 0L && host != null) {
                    host.removeCallbacks(sPageBarSettle)
                }
                sPageBarDisagreeSinceMs = 0L
                return selected
            }
            val now = android.os.SystemClock.uptimeMillis()
            if (sPageBarDisagreeSinceMs == 0L) {
                sPageBarDisagreeSinceMs = now
                if (host != null) {
                    host.postDelayed(sPageBarSettle, PAGE_BAR_SETTLE_MS + 16L)
                }
                return selected
            }
            if (now - sPageBarDisagreeSinceMs < PAGE_BAR_SETTLE_MS) {
                return selected
            }
            if (!sPageWonLogged) {
                sPageWonLogged = true
                LiquidGlassModule.log(android.util.Log.INFO,
                        "bar still reports tab " + selected + " while page " + page
                                + " is on screen; following the page")
            }
            return page
        }

        /**
         * Re-runs the page stretch on a slow timer, asked for from every frame.
         *
         * <p>The apps re-apply their own page metrics whenever they relayout, and
         * they do it silently — no layout change on any view we listen to. When
         * that happens the pages stop short again and the band the bar vacated
         * shows the window's own background: the white strip under the pill, and
         * the grey-and-white patchwork at the end of a scrolled list (#6).
         *
         * <p>Cheap by construction: every step inside {@link #extendPagesToBottom}
         * bails out on its own when its gap is already closed, so a run costs a
         * short walk of the pages down to their scrollers — until something really
         * did move, and then it is repaired within half a second instead of at the
         * next tab switch. The last run lands after the frames stop, which is
         * exactly when a relayout that put the gap back has just finished drawing.
         */
        private val sPageExtent = ClockThrottle(500L) {
            val pager = sPagerRef.get()
            if (pager != null && pager.isAttachedToWindow()) {
                extendPagesToBottom(pager)
            }
        }

        /**
         * The sibling the glass refracts. WeChat puts the pager and the tab bar under
         * the same parent, so the backdrop is whichever sibling is not the bar itself
         * and actually covers the screen.
         */
        private fun findBackdrop(parent: ViewGroup, tabView: View): ViewGroup? {
            var best: ViewGroup? = null
            var bestArea = 0
            val app = LiquidGlassModule.app()
            for (i in 0 until parent.getChildCount()) {
                val c = parent.getChildAt(i)
                if (c == tabView || c !is ViewGroup
                        || c.getVisibility() != View.VISIBLE
                        || (app != null && app.isHiddenSibling(c.javaClass.getName()))) {
                    continue
                }
                val area = c.getWidth() * c.getHeight()
                if (area > bestArea) {
                    bestArea = area
                    best = c
                }
            }
            return best
        }

        /**
         * WeChat paints the bar's opaque colour on the inner LinearLayout
         * ({@code E.setBackgroundColor(...)}). Only flat colour fills are removed —
         * anything else (badge shapes, ripples) is left alone.
         */
        private fun stripSolidBackgrounds(v: View) {
            // The bar and its row are drawn by the glass now, so clear their
            // backgrounds outright rather than only flat fills: WeChat paints the
            // bar's hairline top divider through a non-ColorDrawable background, and
            // leaving it in draws a stray line across the top of the pill that stops
            // short at the row's padding edge.
            if (v.getBackground() != null) {
                v.setBackground(null)
            }
            if (v is ViewGroup) {
                val vg = v
                // Down to the tab columns themselves: each carries a top hairline,
                // and the four of them line up into a divider spanning the row's
                // content box (214..1006 px) right across the pill's top edge.
                // Their children keep theirs (badges, icon states).
                for (i in 0 until vg.getChildCount()) {
                    val c = vg.getChildAt(i)
                    if (c.getBackground() != null) {
                        c.setBackground(null)
                    }
                    if (c is ViewGroup) {
                        val row = c
                        for (j in 0 until row.getChildCount()) {
                            val tab = row.getChildAt(j)
                            if (tab.getBackground() != null) {
                                tab.setBackground(null)
                            }
                        }
                    }
                }
            }
        }

        /**
         * Hides the app's own frosted layer behind the bar.
         *
         * <p>QQ ships one: a 54dp {@code QQBlurViewWrapper} pinned to the bottom of
         * the same FrameLayout, drawn between the page and the tab bar. It is the
         * app's answer to the same problem this module solves, and the two do not
         * compose — left visible it covers the page the glass is meant to refract,
         * so the pill would show a blur of a blur. WeChat has no equivalent and the
         * list is simply empty there.
         */
        private fun hideOwnBlurLayers(parent: ViewGroup, tabView: View) {
            val app = LiquidGlassModule.app()
            if (app == null || app.hiddenSiblings.size == 0) {
                return
            }
            for (i in 0 until parent.getChildCount()) {
                val c = parent.getChildAt(i)
                if (c != tabView && app.isHiddenSibling(c.javaClass.getName())) {
                    sBlurLayerRef = WeakReference(c)
                    if (c.getVisibility() != View.GONE) {
                        c.setVisibility(View.GONE)
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "hid the app's own blur layer: "
                                        + c.javaClass.getName())
                    }
                }
            }
        }

        /**
         * Puts the app's blur layer back, for the path where the pill never
         * arrived. Only ever undoes {@link #hideOwnBlurLayers}, which is why the
         * restored state is unconditionally VISIBLE: nothing else is touched.
         */
        private fun showOwnBlurLayers(parent: ViewGroup) {
            val app = LiquidGlassModule.app()
            if (app == null || app.hiddenSiblings.size == 0) {
                return
            }
            for (i in 0 until parent.getChildCount()) {
                val c = parent.getChildAt(i)
                if (c.getVisibility() == View.GONE
                        && app.isHiddenSibling(c.javaClass.getName())) {
                    c.setVisibility(View.VISIBLE)
                }
            }
        }

        /**
         * Hides the hairline the app rules across the top of its docked bar.
         *
         * <p>QQ draws it as a sibling of the bar — a 1px full-width View with a flat
         * colour — so clearing backgrounds inside the bar never reaches it, and once
         * the bar floats away it is left behind as a line straight across the page.
         * Matched on shape, not class: it is a bare {@code android.view.View}, a name
         * far too common to go by. One pixel tall and nearly the full width is not
         * something else in this layout.
         */
        private fun hideBarHairline(parent: ViewGroup, tabView: View) {
            val density = parent.getResources().getDisplayMetrics().density
            val maxThickness = max(2, (density * 1.5f).roundToInt())
            for (i in 0 until parent.getChildCount()) {
                val c = parent.getChildAt(i)
                if (c == tabView || c.getVisibility() != View.VISIBLE
                        || c is ViewGroup) {
                    continue
                }
                if (c.getHeight() > 0 && c.getHeight() <= maxThickness
                        && c.getWidth() >= parent.getWidth() * 0.9f
                        && c.getBackground() != null) {
                    c.setVisibility(View.GONE)
                    sHairlineRef = WeakReference(c)
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "hid the bar's " + c.getHeight() + "px hairline")
                }
            }
        }

        /**
         * Turns off the divider strips {@code android.widget.TabWidget} draws itself.
         *
         * <p>QQ's bar is a TabWidget subclass, and the strips are painted in
         * {@code dispatchDraw} rather than through the background — clearing the
         * background does not touch them, and they would run right across the pill.
         */
        private fun disableTabWidgetStrips(tabView: View) {
            if (tabView is android.widget.TabWidget) {
                val tw = tabView
                tw.setStripEnabled(false)
                tw.setDividerDrawable(null)
            }
        }

        /**
         * Drops the room the bar holds at its bottom for the navigation bar.
         *
         * <p>A docked bar has to keep its tabs clear of the gesture pill, and QQ
         * does it with bottom padding — 60px here, exactly the navigation inset.
         * Floating puts the pill above that area to begin with, so the reserve
         * survives only as a band of empty glass under the tabs, as tall as the
         * inset. It has to go before the bar's height is read, since that height
         * is what the pill is built to.
         *
         * <p>WeChat reserves nothing (its bar measures 162px with no padding at
         * all), so this is a no-op there.
         *
         * @return the padding removed, which the caller owes the pill's height
         */
        /**
         * Bar height that leaves the same gap above and below the tabs' content.
         *
         * <p>The bar's own height is not trustworthy under edge-to-edge. On some
         * devices 8.0.72 sizes the bar to cover the navigation inset without putting
         * it anywhere {@link #dropNavReserve} can find it, so the bar measures some
         * 20dp taller than what it actually draws. The pill inherits that as a band
         * of dead space along its bottom edge: the tabs sit against the top with a
         * gap underneath — measured at +72px and +53px on the two devices in
         * issue #1, against −3px on a third whose reserve is a single pixel and
         * which therefore cannot reproduce it at all.
         *
         * <p>So it is measured off the content instead. Whatever gap the bar leaves
         * above its icons is the one it means to have; mirroring that below gives
         * the height the bar would have had without the inset, no matter which route
         * the inset took to get in.
         *
         * <p>Only ever shrinks the bar. If the content cannot be located, or the
         * symmetric height would be taller than what the bar reports, the bar's own
         * height stands.
         */
        private fun contentBarHeight(tabRow: ViewGroup?, fallback: Int): Int {
            if (tabRow == null || fallback <= 0) {
                return fallback
            }
            var top = Int.MAX_VALUE
            var bottom = 0
            for (i in 0 until tabRow.getChildCount()) {
                val tab = tabRow.getChildAt(i)
                if (tab.getVisibility() != View.VISIBLE) {
                    continue
                }
                val b = intArrayOf(Int.MAX_VALUE, 0)
                leafBounds(tab, 0, b)
                if (b[0] < b[1]) {
                    val base = tabRow.getTop() + tab.getTop()
                    top = min(top, base + b[0])
                    bottom = max(bottom, base + b[1])
                }
            }
            if (top == Int.MAX_VALUE || bottom <= top) {
                return fallback
            }
            val symmetric = bottom + top
            LiquidGlassModule.log(android.util.Log.INFO,
                    "bar height: content " + top + ".." + bottom
                            + " -> " + symmetric + " (bar reports " + fallback + ")")
            return if (symmetric > 0 && symmetric < fallback) symmetric else fallback
        }

        /** Vertical extent of a tab's drawn content, relative to the tab column. */
        private fun leafBounds(v: View, offset: Int, out: IntArray) {
            if (v.getVisibility() != View.VISIBLE) {
                return
            }
            if (v is ViewGroup) {
                val g = v
                for (i in 0 until g.getChildCount()) {
                    val c = g.getChildAt(i)
                    leafBounds(c, offset + c.getTop(), out)
                }
                return
            }
            if (v.getWidth() <= 0 || v.getHeight() <= 0) {
                return
            }
            out[0] = min(out[0], offset)
            out[1] = max(out[1], offset + v.getHeight())
        }

        private fun dropNavReserve(tabView: View): Int {
            val reserve = tabView.getPaddingBottom()
            if (reserve <= 0) {
                return 0
            }
            tabView.setPadding(tabView.getPaddingLeft(), tabView.getPaddingTop(),
                    tabView.getPaddingRight(), 0)
            LiquidGlassModule.log(android.util.Log.INFO,
                    "dropped the bar's " + reserve + "px navigation reserve")
            return reserve
        }

        private const val EDGE_TAG_KEY = 0x7F5A0002

        /**
         * Lets the pages draw under the gesture bar.
         *
         * <p>WeChat's window stops at the navigation bar, so once the tab bar is
         * lifted off the bottom there is a dead strip below it that nothing ever
         * paints. Asking for the hide-navigation layout grows the window to the
         * whole screen; the navigation inset is then stripped on its way down the
         * tree, because otherwise WeChat's own containers just pad the same gap
         * straight back in.
         *
         * @return whether the window was actually grown
         */
        private fun extendUnderNavBar(ctx: Context): Boolean {
            if (Build.VERSION.SDK_INT < 30) {
                return false
            }
            if (LiquidGlassModule.app() == HostApp.QQ) {
                return false // QQ NT breaks IME window insets if the root decor is hijacked
            }
            try {
                var activity = activityOf(ctx)
                if (activity == null) {
                    activity = sActivityRef.get()
                }
                if (activity == null) {
                    LiquidGlassModule.log(android.util.Log.WARN,
                            "no Activity for the window, bottom strip stays blank")
                    return false
                }
                val w = activity.getWindow()
                val decor = w.getDecorView()
                val first = decor.getTag(EDGE_TAG_KEY) != true

                w.setNavigationBarColor(android.graphics.Color.TRANSPARENT)
                w.setNavigationBarContrastEnforced(false)
                val ctrl = w.getInsetsController()
                if (ctrl != null) {
                    // The gesture pill now sits on WeChat's own content rather than
                    // on a system background, so it has to contrast with that.
                    val light = android.view.WindowInsetsController
                            .APPEARANCE_LIGHT_NAVIGATION_BARS
                    ctrl.setSystemBarsAppearance(if (isNight(ctx)) 0 else light, light)
                }
                decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                        or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
                if (first) {
                    decor.setTag(EDGE_TAG_KEY, true)
                    decor.setOnApplyWindowInsetsListener { v, insets ->
                        val inset = rememberNavigationInset(insets)
                        val host = sHostRef.get()
                        if (host != null
                                && host.getRootView() == v.getRootView()) {
                            syncHostBottomInset(host, inset)
                        }
                        val stripped = WindowInsets.Builder(insets)
                                .setInsets(WindowInsets.Type.navigationBars(),
                                        android.graphics.Insets.NONE)
                                .build()
                        v.onApplyWindowInsets(stripped)
                    }
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "window extended under the navigation bar, inset="
                                    + navInset(decor))
                }
                decor.requestApplyInsets()
                return true
            } catch (t: Throwable) {
                LiquidGlassModule.logErr("could not extend under the nav bar", t)
                return false
            }
        }

        /**
         * Keeps the bottom strip filled without guessing at timings.
         *
         * <p>Coming back from a chat re-runs WeChat's own window setup, and it does
         * so on its own schedule — a delayed one-shot after resume sometimes lands
         * before WeChat has finished handing the navigation inset back. Watching the
         * pager's layout and the window's focus catches it whenever it happens.
         */
        private fun watchBottomInset(host: LiquidGlassHostLayout, backdrop: ViewGroup) {
            backdrop.addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or2, ob ->
                extendPagesToBottom(backdrop)
                // Catches the transition frame itself rather than waiting for the
                // bar's next draw, so the strip never flashes on the way back.
                keepNavBarClear()
            }
            host.getViewTreeObserver().addOnWindowFocusChangeListener { hasFocus ->
                if (!hasFocus) {
                    return@addOnWindowFocusChangeListener
                }
                val a = sActivityRef.get()
                if (a != null) {
                    reassertBottom(a)
                }
            }
        }

        /**
         * Re-applies the edge-to-edge window state and re-stretches the pages.
         *
         * <p>Runs on every resume of an already-installed window. WeChat restores
         * its own system-ui flags when a secondary screen closes, which hands the
         * navigation inset straight back to its containers.
         */
        private fun reassertBottom(activity: Activity) {
            if (!extendUnderNavBar(activity)) {
                return
            }
            val pager = sPagerRef.get()
            if (pager == null) {
                return
            }
            pager.post { extendPagesToBottom(pager) }
            // The insets land a frame or two after the window is re-shown, and the
            // pages can only be stretched once the room is actually there.
            pager.postDelayed({ extendPagesToBottom(pager) }, 400L)
        }



        /**
         * Stops WeChat repainting the navigation bar over the content.
         *
         * <p>The chat screen opens inside LauncherUI — no Activity change, no window
         * focus change — and on its way in it paints the navigation bar opaque,
         * leaving it that way on the way out. That is the strip that reappears at
         * the bottom: not a layout gap, the system bar itself drawn over content
         * that already reaches the edge.
         *
         * <p>Correcting it after the fact is not enough. There is nothing to react
         * to, and a per-frame check only runs while something is being drawn — once
         * the list settles, no frames, no correction. So the call itself is
         * swallowed for this one window instead.
         */

        private fun activityOf(ctx: Context): Activity? {
            var current: Context = ctx
            while (current is android.content.ContextWrapper) {
                if (current is Activity) {
                    return current
                }
                current = current.getBaseContext()
            }
            return null
        }

        private fun navInset(anchor: View): Int {
            try {
                val insets = anchor.getRootWindowInsets()
                return if (insets == null) 0 else navigationInset(insets)
            } catch (t: Throwable) {
                return 0
            }
        }

        /** Returns the last non-zero system inset once our listener has stripped it. */
        private fun rememberNavigationInset(anchor: View): Int {
            val inset = navInset(anchor)
            if (inset > 0) {
                sNavigationInset = inset
            }
            return if (inset > 0) inset else sNavigationInset
        }

        private fun rememberNavigationInset(insets: WindowInsets): Int {
            val inset = navigationInset(insets)
            // Theme recreation sends a transient zero-inset dispatch before the
            // real navigation-bar frame. Do not let that one frame pull an already
            // anchored pill down; the following non-zero dispatch refreshes the
            // cache normally. A process that genuinely starts at zero still keeps
            // zero until it sees a real bar.
            if (inset > 0 || sNavigationInset == 0) {
                sNavigationInset = inset
            }
            return if (inset > 0) inset else sNavigationInset
        }

        private fun navigationInset(insets: WindowInsets): Int {
            if (Build.VERSION.SDK_INT >= 30) {
                return insets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.navigationBars()).bottom
            }
            return insets.getSystemWindowInsetBottom()
        }

        /** Keeps an already-installed pill anchored when system insets change. */
        private fun syncHostBottomInset(host: LiquidGlassHostLayout, inset: Int) {
            val raw = host.getLayoutParams()
            if (raw !is FrameLayout.LayoutParams) {
                return
            }
            val lp = raw
            val density = host.getResources().getDisplayMetrics().density
            val desired = (density * GlassConfig.barOffsetDp).roundToInt() -
                    host.shadowPad() + max(0, inset)
            if (lp.bottomMargin == desired) {
                return
            }
            lp.bottomMargin = desired
            host.setLayoutParams(lp)
            LiquidGlassModule.log(android.util.Log.INFO,
                    "pill bottom anchor refreshed: inset=" + inset
                            + " margin=" + desired)
        }

        /* ---------------- renderer ---------------- */

        private fun isNight(ctx: Context): Boolean {
            val mode = ctx.getResources().getConfiguration().uiMode and
                    android.content.res.Configuration.UI_MODE_NIGHT_MASK
            return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
        }

        private fun attachRenderer(ctx: Context, host: LiquidGlassHostLayout,
                                   backdrop: ViewGroup, density: Float) {
            try {
                val state = GlasmioOverlayState()
                state.dark.value = isNight(ctx)
                host.setOverlayState(state)
                sOverlayState = state

                // Pill glass under the app's own bar; the droplet lens on top of
                // it. The lens samples the page plus the recorded bar surface
                // (combined backdrop) and lifts a hidden replay copy of the tab
                // row scaled lerp(1f, 1.16f, press) (spec GlassBottomBar.kt:
                // 743-747, :1108-1122). Rendered by Glasmio's navigation glass
                // (pinned release tag) instead of hand-written AGSL shaders.
                val glass = GlasmioOverlay.attachPill(host, state, { sPagerRef.get() })
                sGlassRef = WeakReference(glass)
                // The selection lens (Glasmio indicator): a per-tab capsule under
                // the app's glyphs. Re-added per user request; sized to one tab.
                val droplet = GlasmioOverlay.attachDroplet(
                        host, state, { sPagerRef.get() }, { sTabRowRef.get() })
                sDropletRef = WeakReference(droplet)
                // At rest the app's own bar stays the topmost child so its icons,
                // badges and labels remain crisp over both glass layers; under the
                // droplet lens its resting frost would slab them over. During a
                // press the drag controller lifts the lens above the bar for the
                // lift's duration, so the lens' opaque capsule covers the 1f
                // glyphs beneath it (the demo's indicator z-order,
                // GlassBottomBar.kt:1168-1188), and the bar returns to the top
                // slot once the lift settles.
                val bar = sTabViewRef.get()
                if (bar != null) {
                    host.bringChildToFront(bar)
                }
                // The droplet scales past the pill's bounds while held (78/56),
                // and the glass shadow draws into the padding band. Both flags
                // matter: FrameLayout defaults clipToPadding to true, and the host
                // carries 14dp of shadow padding — that alone was shearing off
                // exactly the overflow we wanted to show.
                host.setClipChildren(false)
                host.setClipToPadding(false)
                val tabRow = sTabRowRef.get()
                if (tabRow != null) {
                    val drag = DropletDragController(state, host, tabRow, droplet,
                            bar, density)
                    sDrag = drag
                    host.setDragHandler(drag)
                }

                LiquidGlassModule.log(android.util.Log.INFO,
                        "renderer=Glasmio navigation glass (pill + droplet)"
                                + " drag=" + (tabRow != null))
            } catch (t: Throwable) {
                LiquidGlassModule.logErr("glass renderer unavailable", t)
            }
        }


        /* ---------------- droplet ---------------- */

        /** Resolves hook/getter indices to the row's current visible layout slot. */
        private fun resolveTabSlot(appIndex: Int): Int {
            val tabRow = sTabRowRef.get()
            val selected = TabBarBridge.selectedIndex(tabRow)
            return if (selected >= 0) selected else TabBarBridge.slotForIndex(tabRow, appIndex)
        }

        /**
         * Called from the tab-switch hook on every in-app page switch — WeChat's
         * {@code setTo(int)}, QQ's {@code setCurrentTab(int)}.
         *
         * <p>This doubles as the install trigger: both apps call it once during
         * startup to select the initial tab, and by then the bar is guaranteed to
         * exist — which the decor-view polling cannot guarantee.
         */
        @JvmStatic
        fun onTabChanged(tabView: View, index: Int) {
            var host = sHostRef.get()
            if (host != null && !host.isAttachedToWindow()) {
                resetState()
                host = null
            }
            if (host == null || host.getParent() == null || tabView.getParent() != host) {
                // Not ours (yet). Either the first call of this process, or a fresh
                // LauncherUI instance after the old one was destroyed.
                if (tabView is ViewGroup && tabView.getParent() != null) {
                    tabView.post {
                        try {
                            install(tabView)
                            syncDropletSize(resolveTabSlot(index))
                        } catch (t: Throwable) {
                            LiquidGlassModule.logErr("install from setTo failed", t)
                        }
                    }
                }
                return
            }
            val installedHost = host
            installedHost.post {
                if (scheduleTabStructureRefreshIfNeeded(installedHost)) {
                    return@post
                }
                val slot = resolveTabSlot(index)
                if (slot < 0) {
                    return@post
                }
                syncDropletSize(slot)
                sDrag?.animateToIndex(slot, false)
            }
        }

        /**
         * The glass layers fill whatever the host measures them at, so an
         * install that ran before the bar's first layout would leave the
         * WRAP_CONTENT host free to stretch to the whole screen. Once the bar
         * reports a real height, pin the host to it the way install() would.
         */
        private fun pinHostHeight(host: LiquidGlassHostLayout, tabRow: ViewGroup) {
            val raw = host.getLayoutParams()
            if (raw !is FrameLayout.LayoutParams || raw.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
                return
            }
            val bar = sTabViewRef.get()
            if (bar == null || bar.getHeight() <= 0) {
                return
            }
            val barHeight = contentBarHeight(tabRow, bar.getHeight())
            if (barHeight <= 0) {
                return
            }
            raw.height = barHeight + host.shadowPad() * 2
            host.setLayoutParams(raw)
        }

        /**
         * Sizes and vertically places the droplet for the given tab. Horizontal
         * position and all motion belong to {@link DropletDragController}'s springs.
         *
         * <p>Everything is measured against the host, whose children start at its
         * shadow padding. Reading one level of {@code getTop()} only works while
         * the tab row sits <em>inside</em> the bar; QQ's row <em>is</em> the bar, so
         * the same expression counted that padding twice and dropped the droplet
         * 14dp below — and, through the drag controller's twin expression, 14dp
         * right of — the tab it belongs to, visibly outside the pill. Walking the
         * parents and subtracting the padding is correct for both shapes.
         */
        private fun syncDropletSize(index: Int) {
            try {
                val state = sOverlayState
                val tabRow = sTabRowRef.get()
                val host = sHostRef.get()
                if (state == null || tabRow == null || host == null) {
                    return
                }
                pinHostHeight(host, tabRow)
                if (index < 0) {
                    return
                }
                val tab = TabBarBridge.tabAt(tabRow, index)
                if (tab == null || tab.getWidth() == 0) {
                    return
                }
                // The pill's inner box. Everything outside it is our own shadow
                // padding, which the droplet must neither include nor overhang.
                val pillTop = host.getPaddingTop()
                val pillBottom = host.getHeight() - host.getPaddingBottom()
                if (pillBottom <= pillTop || !ViewGeom.positionIn(tab, host, sPos)) {
                    return
                }
                val density = host.getResources().getDisplayMetrics().density
                // Spec (GlassBottomBar.kt:243-245, :191-193): the lens spans the
                // selected tab's column exactly — the column width is the lens
                // unit, so at the boundary tab the lens edge lands on the content
                // edge, 4dp inside the surface. applyGlasmioBarGeometry rewrites
                // every visible column to (innerW - 8dp)/n with a 4dp row
                // padding, so the tab's own width IS the spec column width on
                // both hosts. Subtracting the inset again (the previous edit)
                // doubled the boundary gap to 8dp and left the lifted edge flush
                // with the surface; the old (rowWidth - insets)/visible formula
                // mis-sized QQ, whose row child count does not match the drawn
                // tab count.
                val w = tab.getWidth()
                // Bar inner width feeds the press-puff denominator in the overlay.
                state.barWidth.value = tabRow.getWidth().toFloat()
                // Diffusion mirrors the standalone control surface's value;
                // the theme hands it to the library materials.
                state.glassDiffusion.value = GlassConfig.glassDiffusion
                // Glasmio lens height = itemHeight = surfaceHeight - 2*4dp = 50dp,
                // sitting 4dp inside the 58dp capsule top and bottom.
                val h = (density * 50f).roundToInt()
                if (w <= 0 || h <= 0) {
                    return
                }
                // Center the indicator capsule in the pill's inner box.
                val top = pillTop + (density * 4f).roundToInt()
                // Horizontal: centre the lens on the selected tab's centre.
                val tabCenterInHost = sPos[0] + tab.getWidth() / 2
                state.dropletWidth.value = w.toFloat()
                state.dropletHeight.value = h.toFloat()
                // Horizontal position belongs to the drag controller's centre
                // spring once it exists: writing it here as well made onTabChanged
                // flash the lens at the new tab and snap it back to the spring's
                // old position (two writers fighting for one state).
                if (sDrag == null) {
                    state.dropletTranslationX.value =
                            (tabCenterInHost - w / 2 - host.getPaddingLeft()).toFloat()
                }
                // The composition's canvas starts at the host's inner box; the
                // bar's own slide is a View transform on the layer, applied on
                // top of this.
                state.dropletTop.value = (top - pillTop).toFloat()
                state.dropletVisible.value = true
                sDropletGeometryKey = dropletGeometryKey(host, tab)
                if (!sDropletLogged) {
                    sDropletLogged = true
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "droplet placed: tab=" + sPos[0] + "," + sPos[1]
                                    + " size=" + w + "x" + h
                                    + " pill=" + pillTop + ".." + pillBottom
                                    + " hostPad=" + host.getPaddingLeft()
                                    + "," + host.getPaddingTop()
                                    + " tabH=" + tab.getHeight())
                }
            } catch (t: Throwable) {
                LiquidGlassModule.logErr("droplet sizing failed", t)
            }
        }

        /** Fingerprint of the bar geometry the droplet was last sized against. */
        private fun dropletGeometryKey(host: LiquidGlassHostLayout, tab: View): Int {
            var key = tab.getWidth()
            key = key * 131 + tab.getHeight()
            key = key * 131 + sPos[1]
            key = key * 131 + host.getHeight()
            return key
        }

        /**
         * Re-places the droplet when the bar's own geometry moved under it.
         *
         * <p>Both apps rebuild parts of the bar on their own schedule — QQ restores
         * its docked tab heights, WeChat re-applies page metrics — and none of that
         * announces itself as a selection change. Without this the droplet keeps a
         * size and offset measured against the old bar until the next tab switch,
         * which is exactly the "glass sitting outside the bar" state.
         */
        private fun maintainDropletGeometry() {
            if (sLastIndex < 0 || sDropletRef.get() == null) {
                return
            }
            val tabRow = sTabRowRef.get()
            val host = sHostRef.get()
            if (tabRow == null || host == null) {
                return
            }
            val tab = TabBarBridge.tabAt(tabRow, sLastIndex)
            if (tab == null || !ViewGeom.positionIn(tab, host, sPos)) {
                return
            }
            if (dropletGeometryKey(host, tab) == sDropletGeometryKey) {
                return
            }
            syncDropletSize(sLastIndex)
        }
    }
}
