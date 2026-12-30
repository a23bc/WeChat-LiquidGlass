package io.github.a23bc.liquidglass

import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.widget.LinearLayout
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.ArrayList
import java.util.HashMap
import java.util.HashSet
import kotlin.math.abs

/**
 * Bridge to the host app's own bottom tab bar.
 *
 * <p>Both targets obfuscate resource ids (AndResGuard turns them into
 * {@code app:id/huj}), so nothing here may look an id up by name. The UI class
 * names survive obfuscation, and with them the one method the app calls on
 * every in-app page switch — exactly the signal the droplet animation needs,
 * and the trigger that installs the pill in the first place.
 *
 * <pre>
 * WeChat: class LauncherUIBottomTabView extends RelativeLayout implements t1
 *         interface t1 { int getCurIdx(); void setTo(int); ... }
 *
 * QQ:     class QQTabWidget extends android.widget.TabWidget
 *         class QQTabLayout extends TabLayout implements FrameFragment$e
 *         interface FrameFragment$e { int getCurrentTab(); void setCurrentTab(int); ... }
 * </pre>
 *
 * <p>The class names themselves live in {@link HostApp}; this class only knows
 * how to work with them.
 */
class TabBarBridge private constructor() {

    companion object {

        @JvmStatic
        fun install(app: HostApp, cl: ClassLoader) {
            if (sHooked) {
                return
            }
            var hooked = 0
            val bound = HashSet<Method>()
            for (className in app.tabViewClasses) {
                val cls: Class<*>
                try {
                    cls = cl.loadClass(className)
                } catch (t: Throwable) {
                    // Expected for QQ: only one of its two bars ships enabled, and
                    // which one depends on a server switch.
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "tab bar class absent in this build: " + className)
                    continue
                }
                for (methodName in app.tabSwitchMethods) {
                    try {
                        val m = switchMethod(cls, methodName)
                        // An inherited method is bound on the class declaring it,
                        // so it reaches every instance of that class — for QQ's
                        // bar, every TabWidget in the process. Only the bar itself
                        // is let through then.
                        val shared = m.declaringClass !== cls
                        if (!bound.add(m)) {
                            continue // a second bar class inheriting the same one
                        }
                        LiquidGlassModule.hookAfter(m, object : LiquidGlassModule.AfterCallback {
                            override fun after(chain: XposedInterface.Chain) {
                                val thiz = chain.thisObject
                                val arg0 = chain.getArg(0)
                                if (thiz is View && arg0 is Int
                                        && (!shared || isTabView(thiz))) {
                                    LiquidGlassInstaller.onTabChanged(thiz, arg0)
                                }
                            }
                        })
                        hooked++
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "hooked " + className + "." + methodName + "(int)"
                                        + (if (shared) " via " + m.declaringClass.name else ""))
                    } catch (t: Throwable) {
                        LiquidGlassModule.log(android.util.Log.WARN,
                                "no " + methodName + "(int) on " + className + ": " + t)
                    }
                }
            }
            sHooked = hooked > 0
            if (!sHooked) {
                LiquidGlassModule.log(android.util.Log.WARN,
                        "tab bar bridge unavailable for " + app + " (layout changed?);"
                                + " falling back to polling alone")
            }
        }

        /**
         * Matches by class name rather than {@code isInstance}. Both apps ship
         * Tinker hot-patching, so the loader that resolved our hook target is not
         * necessarily the loader the live view came from — an identity check
         * silently fails there, while the name always holds.
         */
        @JvmStatic
        fun isTabView(v: View?): Boolean {
            val app = LiquidGlassModule.app()
            return v != null && app != null && app.isTabViewClass(v.javaClass.name)
        }

        /**
         * Locates the tab bar, by class name first and by shape only as a fallback.
         *
         * <p>The name is what actually holds today, and it is exact. The structural
         * pass exists for the day the app renames the class: it is deliberately
         * strict rather than best-effort, because the two failure modes are not
         * comparable. Finding nothing leaves the app with its own bar and costs the
         * user a feature; latching onto the wrong row would reparent some unrelated
         * control into a floating pill and break the app.
         */
        @JvmStatic
        fun locateTabView(root: View?): ViewGroup? {
            val byName = findTabView(root)
            if (byName != null) {
                return byName
            }
            val row = findTabRowByShape(root)
            if (row == null) {
                return null
            }
            val host = tightestWrapper(row)
            LiquidGlassModule.log(android.util.Log.WARN,
                    "tab bar class not found; matched by shape instead: "
                            + host.javaClass.name
                            + " tabs=" + row.childCount)
            return host
        }

        /** Depth-first search for the app's tab bar under {@code root}, by class name. */
        @JvmStatic
        fun findTabView(root: View?): ViewGroup? {
            if (isTabView(root)) {
                return if (root is ViewGroup) root else null
            }
            if (root !is ViewGroup) {
                return null
            }
            val vg = root
            for (i in 0 until vg.childCount) {
                val found = findTabView(vg.getChildAt(i))
                if (found != null) {
                    return found
                }
            }
            return null
        }

        /**
         * The horizontal row holding the tabs.
         *
         * <p>WeChat builds it in code as a plain LinearLayout child of the tab view,
         * so it carries no id at all; QQ's material {@code TabLayout} keeps its tabs
         * in a {@code SlidingTabIndicator}, which is also a horizontal LinearLayout
         * child. QQ's other bar is an {@code android.widget.TabWidget}, which *is*
         * the row — it holds the tabs directly, with no wrapper in between.
         */
        @JvmStatic
        fun findTabRow(tabView: ViewGroup?): ViewGroup? {
            if (tabView == null) {
                return null
            }
            var hiddenFallback: ViewGroup? = null
            for (i in 0 until tabView.childCount) {
                val c = tabView.getChildAt(i)
                if (c is LinearLayout
                        && c.orientation == LinearLayout.HORIZONTAL
                        && c.childCount >= 2) {
                    if (c.visibility == View.VISIBLE) {
                        return c
                    }
                    if (hiddenFallback == null) {
                        hiddenFallback = c
                    }
                }
            }
            // No wrapper: the bar lays the tabs out itself. Covers TabWidget, and
            // shape-matched bars that were located as the row to begin with.
            if (tabView is LinearLayout
                    && tabView.orientation == LinearLayout.HORIZONTAL
                    && tabView.childCount >= 2) {
                return tabView
            }
            if (looksLikeTabRow(tabView)) {
                return tabView
            }
            return hiddenFallback
        }

        /** Number of slots that actually participate in the row's layout. */
        @JvmStatic
        fun tabCount(tabRow: ViewGroup?): Int {
            if (tabRow == null) {
                return 0
            }
            var count = 0
            for (i in 0 until tabRow.childCount) {
                if (tabRow.getChildAt(i).visibility != View.GONE) {
                    count++
                }
            }
            return count
        }

        /** Tab occupying a visible layout slot; GONE placeholders do not count. */
        @JvmStatic
        fun tabAt(tabRow: ViewGroup?, slot: Int): View? {
            if (tabRow == null || slot < 0) {
                return null
            }
            var current = 0
            for (i in 0 until tabRow.childCount) {
                val c = tabRow.getChildAt(i)
                if (c.visibility == View.GONE) {
                    continue
                }
                if (current == slot) {
                    return c
                }
                current++
            }
            return null
        }

        /**
         * Converts an app/logical index to the row's visible layout slot.
         *
         * <p>WeChat tags each tab with its logical index. QQ does not, so its raw
         * child position is used. Either way a GONE feature placeholder is skipped.
         */
        @JvmStatic
        fun slotForIndex(tabRow: ViewGroup?, index: Int): Int {
            if (tabRow == null || index < 0) {
                return -1
            }
            var slot = 0
            var rawSlot = -1
            for (i in 0 until tabRow.childCount) {
                val c = tabRow.getChildAt(i)
                if (c.visibility == View.GONE) {
                    continue
                }
                val tag = c.tag
                if (tag is Int && tag == index) {
                    return slot
                }
                if (i == index) {
                    rawSlot = slot
                }
                slot++
            }
            return rawSlot
        }

        /** Lists the app-owned view classes under {@code root}, for miss diagnosis. */
        @JvmStatic
        fun describeTree(root: View?): String {
            val sb = StringBuilder()
            val app = LiquidGlassModule.app()
            collectNames(root, sb, 0, if (app == null) "com.tencent." else app.uiPrefix)
            return if (sb.length == 0) "(no host-app views)" else sb.toString()
        }

        /**
         * Index of the visually selected tab, read straight off the view state.
         *
         * <p>The switch hooks turn out not to fire on ordinary tab taps in either
         * app, so the selection has to be observed rather than intercepted. Every
         * tab root gets {@code setSelected(true/false)} on each switch, which is
         * both reliable and free to poll.
         */
        @JvmStatic
        fun selectedIndex(tabRow: ViewGroup?): Int {
            if (tabRow == null) {
                return -1
            }
            var slot = 0
            for (i in 0 until tabRow.childCount) {
                val c = tabRow.getChildAt(i)
                if (c.visibility == View.GONE) {
                    continue
                }
                if (c.isSelected()) {
                    return slot
                }
                slot++
            }
            return -1
        }

        /**
         * The selected tab, asked of the bar directly and observed if it will not say.
         *
         * <p>The getter is not something every bar has. WeChat's does. Of QQ's two,
         * only {@code QQTabLayout} answers, and by an accident worth writing down:
         * it inherits {@code getCurrentTab()} from the copy of the material
         * {@code TabLayout} QQ ships, which has been patched to carry that method —
         * the stock class has no such thing. {@code QQTabWidget}, the bar almost
         * everyone actually runs, declares nothing of the sort and inherits
         * {@code android.widget.TabWidget}, which has no getter either, so the
         * lookup always throws there.
         *
         * <p>Hence the fallback rather than a second method name: the selection is
         * already on the views themselves, put there by {@code TabWidget}'s own
         * {@code setCurrentTab}, and {@link #selectedIndex} reads it off them. It is
         * the same signal the per-frame watcher runs on, so a bar that answers
         * neither way was never going to work.
         */
        @JvmStatic
        fun currentIndex(tabView: View?): Int {
            val app = LiquidGlassModule.app()
            if (app == null) {
                return -1
            }
            val row = if (tabView is ViewGroup) findTabRow(tabView) else null
            val selected = selectedIndex(row)
            if (selected >= 0) {
                return selected
            }
            try {
                val m = tabView!!.javaClass.getMethod(app.currentIndexMethod)
                val v = m.invoke(tabView)
                if (v is Int) {
                    val slot = slotForIndex(row, v)
                    if (slot >= 0) {
                        return slot
                    }
                }
            } catch (ignored: Throwable) {
            }
            return -1
        }

        /**
         * Slot whose page the backdrop pager is actually showing, or -1 when that
         * cannot be established.
         *
         * <p>Asked reflectively because the two hosts ship different pagers —
         * WeChat's own {@code ViewPager} subclass, QQ's {@code ViewPager2} — and
         * {@code getCurrentItem()} is the one accessor both carry.
         *
         * <p>Only a row in which every child takes part in the layout is trusted. A
         * GONE tab shifts every later page by one, and following the page is not
         * worth putting the droplet on the wrong tab for.
         */
        @JvmStatic
        fun pageSlot(pager: ViewGroup?, tabRow: ViewGroup?): Int {
            if (pager == null || tabRow == null
                    || tabCount(tabRow) != tabRow.childCount) {
                return -1
            }
            val index = currentItem(pager)
            return if (index >= 0 && tabAt(tabRow, index) != null) index else -1
        }

        /** The pager's current page, or -1 when it is not a pager we can ask. */
        @JvmStatic
        fun currentItem(pager: Any?): Int {
            if (pager == null) {
                return -1
            }
            val getter = pageGetter(pager.javaClass)
            if (getter == null) {
                return -1
            }
            try {
                val value = getter.invoke(pager)
                if (value is Int) {
                    return value
                }
            } catch (ignored: Throwable) {
            }
            return -1
        }

        /**
         * Restores the page transition both hosts throw away on a tab tap.
         *
         * <p>Neither app animates the swap itself: the bar handler calls
         * {@code setCurrentItem(index, false)} and the pages hard-cut. Rewriting
         * that one flag to true hands the slide back to the pager, which is the
         * motion the droplet was already animating alongside.
         *
         * <p>A one-page move is the shape the hosts' own page-change handling was
         * written for — a finger can only ever drag across one boundary — so that
         * case is simply handed to the pager. Anything longer has to be earned:
         *
         * <p>WeChat hangs the ActionBar's title visibility and the tab/fragment
         * bookkeeping off {@code onPageScrolled}, keyed on the page and offset the
         * pager reports against the tab index the bar holds. A page the user is
         * merely passing over is reported with a non-zero offset, and the host
         * treats those as motion — but when a frame lands <em>exactly</em> on an
         * intermediate boundary the offset arrives as {@code 0.0f}, which the host
         * reads as "this page has settled": it moves its own selection onto that
         * page, resumes that page's fragment and marks it resumed. Two jumps in a
         * row — the reported 微信↔我 double tap, which crosses two pages each way —
         * then leave the title view at {@code View.GONE} and the top bar comes back
         * blank.
         *
         * <p>So a longer jump is only animated when the intermediate settles can be
         * held back from the app's listeners ({@link #holdIntermediateSettles}),
         * which leaves the app seeing exactly the event sequence a hard cut gives
         * it while the pages still slide. If that filter cannot be installed the
         * jump falls back to the app's own hard cut.
         *
         * <p>Hooked once and left in place: the method belongs to the app's class,
         * not to the instance, so re-hooking on every install would stack
         * redundant chains on the same executable.
         */
        @JvmStatic
        fun tryHookPager(pager: ViewGroup?) {
            if (sHookedPager || pager == null) return
            try {
                var cls: Class<*>? = pager.javaClass
                var setItemBool: Method? = null
                while (cls != null && cls !== Any::class.java) {
                    try {
                        setItemBool = cls.getDeclaredMethod("setCurrentItem", Int::class.java, Boolean::class.java)
                        break
                    } catch (ignored: NoSuchMethodException) {
                    }
                    cls = cls.superclass
                }
                if (setItemBool != null) {
                    val setItemSmooth = setItemBool
                    LiquidGlassModule.hookIntercept(setItemSmooth, object : LiquidGlassModule.InterceptCallback {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            // Binding is per class, so every pager in the app lands
                            // here. On QQ the declaring class is AndroidX's own
                            // ViewPager2, shared with the profile card carousel and
                            // every TabLayoutMediator in the app; on WeChat it is the
                            // WxViewPager base of the home pager. Only the backdrop the
                            // glass is refracting may be rewritten — everywhere else an
                            // instant jump is what the app asked for, and turning it
                            // into a scroll animates UI this module has no business
                            // touching.
                            val self = chain.thisObject
                            if (self !== LiquidGlassInstaller.currentPager()) {
                                return chain.proceed()
                            }
                            val args = chain.getArgs().toTypedArray()
                            if (args.size >= 2 && args[1] is Boolean && args[1] as Boolean) {
                                return chain.proceed() // already a slide
                            }
                            if (args.size < 1 || args[0] !is Int) {
                                return chain.proceed()
                            }
                            val target = args[0] as Int
                            val current = currentItem(self)
                            if (current < 0) {
                                return chain.proceed() // a pager we cannot ask
                            }
                            val distance = abs(target - current)
                            if (distance == 0) {
                                return chain.proceed() // the pager's own no-op
                            }
                            // This call is the live intent: whatever an earlier jump was
                            // still holding back ends here. Whether this call may ride
                            // the app's own hard cut through depends on how soon after
                            // the previous jump was armed it arrives. Requests arriving
                            // back to back at machine speed are the app's own doing and
                            // the pager cannot merge them with a slide under way; a human
                            // tapping tabs leaves gaps of hundreds of milliseconds and
                            // is an ordinary tap that takes the smooth rewrite back.
                            val nowMs = android.os.SystemClock.uptimeMillis()
                            val hadInFlightJump = sJumpTarget >= 0
                                    && nowMs - sJumpArmMs <= HARD_CUT_WINDOW_MS
                            sJumpTarget = -1
                            if (hadInFlightJump) {
                                // A slide of ours is still running and the app now asks
                                // for a different page. Rewriting this call to a slide as
                                // well would start a second scroll on top of the first,
                                // and the pager cannot reconcile two overlapping scrolls:
                                // it ends the second one early and leaves the rendered
                                // page behind the page the pager state has already moved
                                // to. Handing the app's own hard cut through instead cancels
                                // the slide under way and lands on the page it asked for,
                                // which is the outcome the app wanted.
                                LiquidGlassModule.log(android.util.Log.INFO,
                                        "hard cut to " + target + "; a slide was still running")
                                return chain.proceed()
                            }
                            if (distance > 1) {
                                // Only if the host can be kept from seeing the pages the
                                // slide passes over; otherwise its own hard cut.
                                if (self !is ViewGroup
                                        || !holdIntermediateSettles(self)) {
                                    if (!sFilterRefused) {
                                        sFilterRefused = true
                                        LiquidGlassModule.log(android.util.Log.WARN,
                                                "no page callbacks to filter on "
                                                        + self.javaClass.name
                                                        + "; jumps over more than one page"
                                                        + " keep the app's hard cut")
                                    }
                                    return chain.proceed()
                                }
                                val armedAtMs = android.os.SystemClock.uptimeMillis()
                                sJumpTarget = target
                                sJumpDeadlineMs = armedAtMs + JUMP_WINDOW_MS
                                sJumpArmMs = armedAtMs
                                LiquidGlassModule.log(android.util.Log.INFO,
                                        "sliding " + current + " -> " + target
                                                + " with the settled pages held back")
                            }
                            // Re-enters this same hook one level down, where smooth is
                            // now true and the branch above proceeds: that is what
                            // stops it recursing.
                            setItemSmooth.invoke(self, args[0], true)
                            return null // swallow the original hard-cut call
                        }
                    })
                    sHookedPager = true
                    LiquidGlassModule.log(android.util.Log.INFO,
                            "hooked " + setItemBool.declaringClass.name
                                    + ".setCurrentItem(int, boolean) for the backdrop's"
                                    + " page transition")
                } else {
                    LiquidGlassModule.log(android.util.Log.WARN,
                            "no setCurrentItem(int, boolean) on " + pager.javaClass
                                    + ", pages will hard-cut between tabs")
                }
            } catch (t: Throwable) {
                LiquidGlassModule.log(android.util.Log.WARN,
                        "could not hook the backdrop pager: " + t)
            }
        }
    }
}

@Volatile
private var sHooked = false

/**
 * The bar's own tab-switch method, or the one it inherits if it has none.
 *
 * <p>The bar's own copy is preferred because a hook on it reaches that class
 * alone. QQ's {@code QQTabWidget} carries a pass-through override in 9.3.55
 * to 9.3.70, but the Google Play build 8.2.11 declares none and runs
 * {@code android.widget.TabWidget}'s as is. Asking for the declared method
 * only left that build with nothing hooked, so the bar was found by the
 * resume polling or not at all.
 */
private fun switchMethod(cls: Class<*>, name: String): Method {
    try {
        return cls.getDeclaredMethod(name, Int::class.java)
    } catch (e: NoSuchMethodException) {
        return cls.getMethod(name, Int::class.java)
    }
}
/** Tabs a bottom bar can plausibly have. */
private const val MIN_TABS = 3
private const val MAX_TABS = 5
/** A tab has to be tall enough to stack an icon over a label. */
private const val MIN_TAB_HEIGHT_DP = 32f
/**
 * Whether this group is laid out the way a bottom tab row is.
 *
 * <p>Every one of these has to hold. The geometry alone would still admit a
 * toolbar or a row of action buttons, so it is the last test that decides:
 * either the children carry their own index as a tag, or exactly one of them
 * is selected. Ordinary button rows do neither.
 */
private fun looksLikeTabRow(v: View?): Boolean {
    if (v !is ViewGroup || v.visibility != View.VISIBLE
            || v.width <= 0 || v.height <= 0) {
        return false
    }
    val g = v
    var first: View? = null
    var prevRight = Int.MIN_VALUE
    var tabs = 0
    var selected = 0
    var indexTagged = true
    for (i in 0 until g.childCount) {
        val c = g.getChildAt(i)
        if (c.visibility != View.VISIBLE) {
            continue
        }
        if (first == null) {
            first = c
        } else if (abs(c.width - first.width) > 2) {
            return false // tabs share one width
        }
        if (c.left < prevRight) {
            return false // side by side, in order, not overlapping
        }
        prevRight = c.right
        val tag = c.tag
        if (tag !is Int || tag != i) {
            indexTagged = false
        }
        if (c.isSelected()) {
            selected++
        }
        tabs++
    }
    if (first == null || tabs < MIN_TABS || tabs > MAX_TABS) {
        return false
    }
    val root = v.rootView
    if (root == null || root.width <= 0 || root.height <= 0) {
        return false
    }
    if (v.width < root.width * 0.6f) {
        return false // a tab bar spans most of the screen
    }
    val density = v.resources.displayMetrics.density
    if (first.height < MIN_TAB_HEIGHT_DP * density) {
        return false
    }
    val loc = IntArray(2)
    val rootLoc = IntArray(2)
    v.getLocationOnScreen(loc)
    root.getLocationOnScreen(rootLoc)
    val fromBottom = ((rootLoc[1] + root.height) - (loc[1] + v.height)).toFloat()
    if (fromBottom > root.height * 0.25f) {
        return false // and sits at the bottom of it
    }
    return indexTagged || selected == 1
}
/** Lowest group on screen that passes {@link #looksLikeTabRow}. */
private fun findTabRowByShape(root: View?): ViewGroup? {
    if (root == null || root.visibility != View.VISIBLE) {
        return null
    }
    if (root is LiquidGlassHostLayout) {
        return null // our own bar, already installed
    }
    var best: ViewGroup? = if (looksLikeTabRow(root)) root as ViewGroup else null
    if (root is ViewGroup) {
        val g = root
        for (i in 0 until g.childCount) {
            val found = findTabRowByShape(g.getChildAt(i))
            if (found != null && (best == null || lowerOnScreen(found, best))) {
                best = found
            }
        }
    }
    return best
}
private fun lowerOnScreen(a: View, b: View): Boolean {
    val la = IntArray(2)
    val lb = IntArray(2)
    a.getLocationOnScreen(la)
    b.getLocationOnScreen(lb)
    return la[1] + a.height > lb[1] + b.height
}
/**
 * The smallest container that wraps the row, which is what gets reparented.
 *
 * <p>Stops as soon as an ancestor is taller than the row by any real margin:
 * past that it is a page, not the bar.
 */
private fun tightestWrapper(row: ViewGroup): ViewGroup {
    var best = row
    var p: ViewParent? = row.parent
    while (p is ViewGroup && p !is LiquidGlassHostLayout) {
        val g = p
        if (g.height > row.height * 1.6f) {
            break
        }
        best = g
        p = g.parent
    }
    return best
}
private fun collectNames(v: View?, sb: StringBuilder, depth: Int, prefix: String) {
    if (v == null || depth > 30 || sb.length > 2000) {
        return
    }
    val n = v.javaClass.name
    if (n.startsWith(prefix) || n.contains("TabView") || n.contains("TabWidget")) {
        sb.append(depth).append(':').append(n).append(' ')
    }
    if (v is ViewGroup) {
        val vg = v
        for (i in 0 until vg.childCount) {
            collectNames(vg.getChildAt(i), sb, depth + 1, prefix)
        }
    }
}
/** One hook per process; the instance it applies to is resolved per call. */
@Volatile
private var sHookedPager = false
/** Pager class → its page getter; the callers run on every frame. */
private val sPageGetters = HashMap<Class<*>, Method>()
private val sNotAPager = HashSet<Class<*>>()

private fun pageGetter(pagerClass: Class<*>): Method? {
    val cached = sPageGetters[pagerClass]
    if (cached != null) {
        return cached
    }
    if (sNotAPager.contains(pagerClass)) {
        return null
    }
    var found: Method? = null
    try {
        found = pagerClass.getMethod("getCurrentItem")
    } catch (ignored: Throwable) {
        // A backdrop that is not a pager at all: remembered as an answer of
        // its own, so the lookup happens once rather than per frame.
    }
    if (found == null) {
        sNotAPager.add(pagerClass)
    } else {
        sPageGetters[pagerClass] = found
    }
    return found
}

/* ---------------- long jump: hold back the intermediate settles -------- */
/**
 * Page an in-flight rewritten scroll is heading for, or -1 when none is.
 *
 * <p>Only a jump of more than one page ever sets it. A ±1 move is the shape
 * a drag produces, and the app has always handled that event sequence, so
 * there is nothing to hold back there.
 */
@Volatile
private var sJumpTarget = -1
/** Uptime millis after which {@link #sJumpTarget} stops being honoured. */
@Volatile
private var sJumpDeadlineMs: Long = 0
/**
 * Uptime millis at which {@link #sJumpTarget} was armed: the start of
 * the window in which the next jump request may take the app's own hard
 * cut through ({@link #HARD_CUT_WINDOW_MS}).
 */
@Volatile
private var sJumpArmMs: Long = 0
/**
 * How long a rewritten scroll may keep the filter open. The pager caps its
 * own animation at 600ms and the settle that follows is a frame or two
 * behind that; this only has to outlast it, and to be short enough that an
 * interrupted slide cannot leave the filter armed.
 */
private const val JUMP_WINDOW_MS = 800L
/**
 * How soon after a jump is armed the next jump request may arrive and
 * still take the app's own hard cut through instead of the smooth
 * rewrite. Back-to-back tab requests come at two distinct speeds: a
 * host's return path fires its pair at machine speed (measured 4-28ms
 * apart), while a human tapping tabs in rapid succession leaves gaps of
 * a couple of hundred milliseconds (a fast double tap measured 217ms
 * apart). This window sits between the two speeds so only the machine
 * pair rides the hard cut. It is independent of JUMP_WINDOW_MS above,
 * which bounds how long intermediate settles stay withheld and has no
 * say in this decision.
 */
private const val HARD_CUT_WINDOW_MS = 80L
/** Listener classes already carrying the filter. */
private val sFilteredListeners = HashSet<Class<*>>()
private var sFilterLogged = false
private var sFilterRefused = false
/**
 * Keeps the app's page-change listeners from being told that a page the
 * slide is merely passing over has settled.
 *
 * <p>Nothing is added to what the app sees; the filter only withholds the
 * {@code positionOffset == 0} callback for pages that are not the
 * destination — the signal the host reads as "this page settled" and acts
 * on by moving its own tab selection and resuming that page. Everything the
 * slide animates on (the non-zero offsets that drive the bar's colour
 * cross-fade) still arrives, and so does the destination's own settle, so
 * the app's bookkeeping runs exactly as it would after a hard cut while the
 * pages still slide.
 *
 * <p>Found by shape rather than by name: the listeners are whatever the
 * pager holds in a list field, or in a field that answers the page callback,
 * so no host class is named here. Anything under {@code android*} /
 * {@code androidx*} is left alone — that is dispatch plumbing shared with
 * the rest of the app, and holding a callback back there would reach UI this
 * module has no business touching.
 *
 * @return whether every listener the pager currently has is filtered, i.e.
 *     whether a long jump can be animated without the app misreading it.
 */
private fun holdIntermediateSettles(pager: ViewGroup): Boolean {
    val listeners = pageListeners(pager)
    if (listeners.isEmpty()) {
        return false
    }
    var ready = true
    for (i in 0 until listeners.size) {
        val cls = listeners[i]!!.javaClass
        if (sFilteredListeners.contains(cls)) {
            continue
        }
        val scrolled = pageCallback(cls, "onPageScrolled",
                Int::class.java, Float::class.java, Int::class.java)
        if (scrolled == null) {
            ready = false
            continue
        }
        try {
            LiquidGlassModule.hookIntercept(scrolled, object : LiquidGlassModule.InterceptCallback {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val target = sJumpTarget
                    if (target >= 0) {
                        if (android.os.SystemClock.uptimeMillis() > sJumpDeadlineMs) {
                            sJumpTarget = -1
                        } else {
                            val args = chain.getArgs().toTypedArray()
                            val page = if (args.size > 0 && args[0] is Int) args[0] as Int else Int.MIN_VALUE
                            val offset = if (args.size > 1 && args[1] is Float) args[1] as Float else -1f
                            if (offset == 0f) {
                                if (page != target) {
                                    LiquidGlassModule.log(android.util.Log.INFO,
                                            "settle of page " + page
                                                    + " held back (sliding to "
                                                    + target + ")")
                                    return null // passed over, not settled
                                }
                                sJumpTarget = -1 // arrived
                                LiquidGlassModule.log(android.util.Log.INFO,
                                        "settle of page " + page
                                                + " passed through; slide done")
                            }
                        }
                    } else if (chain.getArgs().size > 1
                            && chain.getArg(1) is Float
                            && chain.getArg(1) as Float == 0f) {
                        // No jump of ours in flight: whatever the app is doing
                        // with this settle is its own business, but it is the
                        // one event the top bar is rebuilt from, so it is worth
                        // a line when it goes wrong on a device.
                        LiquidGlassModule.log(android.util.Log.INFO,
                                "settle of page " + chain.getArg(0))
                    }
                    return chain.proceed()
                }
            })
            val stateChanged = pageCallback(cls,
                    "onPageScrollStateChanged", Int::class.java)
            if (stateChanged != null) {
                LiquidGlassModule.hookIntercept(stateChanged, object : LiquidGlassModule.InterceptCallback {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        val args = chain.getArgs().toTypedArray()
                        if (args.size > 0 && args[0] is Int) {
                            val state = args[0] as Int
                            LiquidGlassModule.log(android.util.Log.INFO,
                                    "scroll state " + state
                                            + (if (sJumpTarget >= 0)
                                                " (jump to " + sJumpTarget + ")"
                                            else ""))
                            if (state == 1) {
                                // DRAGGING: a finger took over, so the jump is
                                // over and its destination will never report.
                                sJumpTarget = -1
                            }
                        }
                        return chain.proceed()
                    }
                })
            }
            sFilteredListeners.add(cls)
            if (!sFilterLogged) {
                sFilterLogged = true
                LiquidGlassModule.log(android.util.Log.INFO,
                        "page callbacks filtered on " + cls.name
                                + "; long tab jumps will slide")
            }
        } catch (t: Throwable) {
            LiquidGlassModule.logErr("could not filter page callbacks", t)
            ready = false
        }
    }
    return ready
}
/** The pager's page-change listeners, found by shape and never by name. */
private fun pageListeners(pager: ViewGroup): ArrayList<Any?> {
    val found = ArrayList<Any?>(2)
    var k: Class<*>? = pager.javaClass
    while (k != null && k !== Any::class.java) {
        val fields: Array<Field>
        try {
            fields = k.declaredFields
        } catch (t: Throwable) {
            k = k.superclass
            continue
        }
        for (f in fields) {
            if (Modifier.isStatic(f.modifiers)) {
                continue
            }
            val value: Any?
            try {
                f.isAccessible = true
                value = f.get(pager)
            } catch (t: Throwable) {
                continue
            }
            if (value is List<*>) {
                try {
                    for (item in value) {
                        if (isPageListener(item)) {
                            found.add(item)
                        }
                    }
                } catch (ignored: Throwable) {
                    // A list the app mutates under us is not the one holding
                    // the listeners; another field will answer.
                }
            } else if (isPageListener(value)) {
                found.add(value)
            }
        }
        k = k.superclass
    }
    return found
}
private fun isPageListener(o: Any?): Boolean {
    return o != null
            && !o.javaClass.name.startsWith("android")
            && pageCallback(o.javaClass, "onPageScrolled",
                    Int::class.java, Float::class.java, Int::class.java) != null
}
/** The callback as declared on {@code cls} or on an app base of it. */
private fun pageCallback(cls: Class<*>, name: String, vararg params: Class<*>): Method? {
    var k: Class<*>? = cls
    while (k != null && k !== Any::class.java) {
        if (k.name.startsWith("android")) {
            return null
        }
        try {
            return k.getDeclaredMethod(name, *params)
        } catch (ignored: NoSuchMethodException) {
        } catch (ignored: Throwable) {
        }
        k = k.superclass
    }
    return null
}
