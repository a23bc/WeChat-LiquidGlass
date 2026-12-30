package io.github.a23bc.liquidglass

import android.graphics.RecordingCanvas
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import com.kyant.shapes.Capsule
import io.github.neoruaa.glasmio.core.GlassAppearance
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.glass.navigationGlassBackground
import io.github.neoruaa.glasmio.glass.rememberNavigationInnerShadows
import io.github.neoruaa.glasmio.glass.NativeControlLensStyle
import io.github.neoruaa.glasmio.glass.render.drawPlainBackdrop
import io.github.neoruaa.glasmio.glass.nativeControlLens
import io.github.neoruaa.glasmio.glass.InteractiveHighlight
import io.github.neoruaa.glasmio.glass.render.rememberGlassMaterialContext
import io.github.neoruaa.glasmio.glass.render.backdrops.LayerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberCombinedBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.emptyBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberCanvasBackdrop
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * How far past the element the native sampler paints. Glasmio samples a
 * band around the shape for refraction and edge effects; the exact band
 * is the library's, so the margin is deliberately generous. Anything
 * beyond the canvas is clipped away anyway.
 */
private const val SAMPLE_MARGIN_DP = 64

/**
 * The whole Glasmio layer of the module.
 *
 * <p>The hook layer ([LiquidGlassInstaller] and friends) still finds the host
 * app's tab bar, reparents it and drives the springs. What it no longer owns
 * is anything visual: the glass pill and the selection droplet are two
 * [ComposeView]s inside [LiquidGlassHostLayout], rendered by Glasmio's
 * navigation-glass material (pinned to its published release tag). The native
 * bar stays on top and fully interactive at rest, so icons, badges, unread
 * counts and long-press menus remain the app's own; a press only lifts the
 * lens above it for the lift's duration, and touches still reach the bar.
 *
 * <p>[GlasmioOverlayState] is the one bridge: plain snapshot state the Java
 * side writes on the UI thread and the composition reads. Glasmio's backdrop
 * contract is fed through [rememberCanvasBackdrop]: the lambda draws the live
 * native views (pages, tab row) with the same display-list replay
 * [Backdrop] uses, so the glass refracts what is really on screen.
 */
class GlasmioOverlayState {

    /** Dark or light, resolved by the host layout's theme probe. */
    @JvmField val dark = mutableStateOf(false)

    /** The droplet only appears once its geometry has been placed. */
    @JvmField val dropletVisible = mutableStateOf(false)

    /** Droplet rect inside the host's inner box (shadow padding excluded), px. */
    @JvmField val dropletTop = mutableFloatStateOf(0f)
    @JvmField val dropletWidth = mutableFloatStateOf(0f)
    @JvmField val dropletHeight = mutableFloatStateOf(0f)

    /** Horizontal position in px: resting column plus the drag spring's value. */
    @JvmField val dropletTranslationX = mutableFloatStateOf(0f)

    /** Press progress 0..1; drives the lens fade-in and the pill's reaction. */
    @JvmField val pressProgress = mutableFloatStateOf(0f)

    /** Normalized Clear..Tinted diffusion, mirrored from the control surface. */
    @JvmField val glassDiffusion = mutableFloatStateOf(0.5f)

    /** Bar inner width in px, the denominator of the press puff scale. */
    @JvmField val barWidth = mutableFloatStateOf(0f)

    /** Lens flex scale factors from Glasmio's loupeFlex (acceleration-driven,
     * IosLoupeMotion.kt:352-388; stacked onto panelPressScale per
     * GlassBottomBar.kt:944-948); 1 at rest. */
    @JvmField val dropletScaleX = mutableFloatStateOf(1f)
    @JvmField val dropletScaleY = mutableFloatStateOf(1f)

    /** Leading-edge drift of the flex (flexDrift), px; spec GlassBottomBar.kt:947-948. */
    @JvmField val flexOffsetX = mutableFloatStateOf(0f)

    /** Draw-level re-record tick: the stale-watch bumps it whenever the host's
     *  pages move. Reading it inside the backdrop draw scopes registers the
     *  snapshot observer that dirties the Compose layer (invalidateDraw), so
     *  Backdrop.draw re-records; a bare View.invalidate() only replays the
     *  cached layer (compose 1.12.1 GraphicsLayerOwnerLayer.android.kt:278-302,
     *  AndroidComposeView.android.kt:2233-2238) and never re-records. */
    @JvmField val backdropTick = mutableFloatStateOf(0f)

    /** Draw-level re-record tick for the hidden lens source copy: the installer
     * bumps it when the tab row is rebound (structure refresh / reparent), so the
     * replay re-captures the fresh row instead of a stale one. */
    @JvmField val tabRowEpoch = mutableFloatStateOf(0f)

    /**
     * The bar surface's rendered layer (spec ownBarBackdrop, GlassBottomBar.kt:436,
     * 1026). The pill composition records it; the droplet composition folds it
     * into the lens source so the lens samples panel-over-page, not raw page.
     */
    @JvmField val barSurfaceBackdrop = mutableStateOf<LayerBackdrop?>(null)
}

/** Glasmio bar press puff lift, in dp (NavigationIndicatorGeometry expansion). */
private const val BAR_LIFT_DP = 14.55f

/** Lens source tab content scale ceiling, demo GlassBottomBar.kt:743-747:
 * the hidden lens source copy scales lerp(1f, 1.16f, press). The visible side
 * stays 1f (spec visibleTabContentScale, GlassBottomBar.kt:740-742). */
private const val LENS_SOURCE_TAB_SCALE = 1.16f

/** Debug: draw conspicuous bar/lens edge outlines + log geometry to measure overhang. */
private const val DEBUG_EDGE = false

/** Finite guards for values written by the Java motion layer. */
private fun Float.san0(): Float = if (isFinite()) this else 0f

private fun Float.san1(): Float = if (isFinite()) this else 1f

object GlasmioOverlay {

    @JvmStatic
    fun attachPill(
        host: LiquidGlassHostLayout,
        state: GlasmioOverlayState,
        pager: () -> ViewGroup?,
    ): ComposeView {
        val view = ComposeView(host.context)
        // Index 0: under the app's own bar, which keeps its glyphs on top.
        host.addView(view, 0, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT))
        ensureOwners(view)
        attachStaleWatch(view, state, pager)
        view.setContent { PillGlass(state, pager) }
        return view
    }

    @JvmStatic
    fun attachDroplet(
        host: LiquidGlassHostLayout,
        state: GlasmioOverlayState,
        pager: () -> ViewGroup?,
        tabs: () -> ViewGroup?,
    ): ComposeView {
        val view = ComposeView(host.context)
        // Added last, but the installer lifts the app's bar back to the top so
        // the lens sits under the glyphs at rest: the lens refracts the live
        // page and the app's own icons/labels stay crisp on top. During a press
        // the drag controller swaps the lens back above the bar so its opaque
        // capsule covers the 1f glyphs (demo GlassBottomBar.kt:1168-1188).
        host.addView(view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT))
        ensureOwners(view)
        attachStaleWatch(view, state, pager)
        view.setContent { DropletGlass(state, pager, tabs) }
        return view
    }

    /**
     * The host apps are not ComponentActivities, so their view trees carry no
     * owner tags, and compose 1.12 insists on two of them in two places.
     * The window recomposer is built against the window's content child, the
     * view whose parent is android.R.id.content (WindowRecomposer_androidKt
     * walks up exactly that far), and needs a lifecycle owner there. The
     * ComposeViewContext is resolved against findViewTreeComposeViewRoot(),
     * the shallowest view carrying the lifecycle and saved-state owner tags;
     * with both tags on the ComposeView itself that is the ComposeView, where
     * a missing lifecycle or saved-state owner throws outright. WeChat and QQ
     * provide none of these, so pin fallbacks on both spots. The overlay uses
     * no view models and no saved state; the owners just have to exist.
     *
     * <p>The ViewTree*Owner tags are set reflectively: these KMP leaf
     * artifacts do not surface their androidMain classes on the Kotlin
     * compile classpath (a Gradle/AGP quirk), while at runtime compose pulls
     * the very same classes in, and keep rules hold their names.
     */
    private fun ensureOwners(view: View) {
        ensureOwnersOn(view)
        // Mirror compose's content-child walk for the recomposer's own
        // lifecycle lookup: the topmost view under android.R.id.content, or
        // the view-tree boundary if the walk hits one first.
        var current: View = view
        var steps = 0
        while (steps++ < 100) {
            val parent = current.parent
            if (parent == null) {
                break
            }
            if (parent !is View) {
                ensureOwnersOn(current)
                break
            }
            if (parent.id == android.R.id.content) {
                ensureOwnersOn(current)
                break
            }
            current = parent
        }
    }

    private fun ensureOwnersOn(view: View) {
        if (viewTreeOwnerGet(lifecycleOwnerClass, view) == null) {
            viewTreeOwnerSet(
                lifecycleOwnerClass, view, LifecycleOwner::class.java,
                FallbackOwner())
        }
        if (viewTreeOwnerGet(savedStateOwnerClass, view) == null) {
            viewTreeOwnerSet(
                savedStateOwnerClass, view, SavedStateRegistryOwner::class.java,
                FallbackOwner())
        }
    }

    /**
     * savedstate 1.3 folds LifecycleOwner into SavedStateRegistryOwner, so one
     * fallback type covers both tags: a registry pinned to RESUMED and a
     * saved-state controller that is never attached, because nothing in the
     * overlay saves or restores anything.
     */
    private class FallbackOwner : SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this)

        init {
            registry.currentState = Lifecycle.State.RESUMED
        }

        override val lifecycle: Lifecycle
            get() = registry

        override val savedStateRegistry: SavedStateRegistry
            get() = controller.savedStateRegistry
    }

    private val lifecycleOwnerClass: Class<*>? by lazy {
        classOrNull("androidx.lifecycle.ViewTreeLifecycleOwner")
    }

    private val savedStateOwnerClass: Class<*>? by lazy {
        classOrNull("androidx.savedstate.ViewTreeSavedStateRegistryOwner")
    }

    private fun classOrNull(name: String): Class<*>? = try {
        Class.forName(name)
    } catch (t: Throwable) {
        LiquidGlassModule.logErr("$name absent; ComposeView may not attach", t)
        null
    }

    private fun viewTreeOwnerGet(cls: Class<*>?, view: View): Any? {
        cls ?: return null
        return try {
            cls.getMethod("get", View::class.java).invoke(null, view)
        } catch (t: Throwable) {
            null
        }
    }

    private fun viewTreeOwnerSet(
        cls: Class<*>?,
        view: View,
        ownerType: Class<*>,
        owner: Any,
    ) {
        cls ?: return
        try {
            cls.getMethod("set", View::class.java, ownerType)
                .invoke(null, view, owner)
        } catch (t: Throwable) {
            LiquidGlassModule.logErr(
                "could not install a fallback view-tree owner", t)
        }
    }

    /**
     * Re-records the backdrop only when something beneath the glass actually
     * moved, mirroring the old panel's stale check: asked from the draw
     * listener so the invalidate lands in this very frame, and a quiet screen
     * stops drawing. [View.isDirty] on the pager covers scrolling and list
     * rebuilds; the position/scale probe covers the bar being slid or grown.
     */
    private fun attachStaleWatch(
        view: View,
        state: GlasmioOverlayState,
        pager: () -> ViewGroup?,
    ) {
        var captured = false
        var recapturedLastFrame = false
        var wasMoving = false
        var capturedX = 0
        var capturedY = 0
        var capturedScale = 1f
        var capturedScrollX = 0
        var capturedScrollY = 0
        var capturedTransX = 0f
        var capturedTransY = 0f
        val probe = IntArray(2)
        // The host slides pages with raw scroll/translation that never dirties
        // the pager's display list (WeChat's pager is the case in point), so
        // isDirty() alone leaves the capture stale for the whole swipe and the
        // glass only refreshes once the switch settles. Watch the transforms.
        fun pagerMoved(p: ViewGroup): Boolean {
            return p.scrollX != capturedScrollX || p.scrollY != capturedScrollY
                    || p.translationX != capturedTransX || p.translationY != capturedTransY
        }
        val preDraw = ViewTreeObserver.OnPreDrawListener {
            val p = pager()
            val moving = p != null && view.width > 0 && view.isShown
                    && p.isShown && pagerMoved(p)
            if (moving) {
                // Tick every frame the pager moves: the snapshot write dirties
                // the Compose layer so this frame's dispatchDraw re-records the
                // backdrop; view.invalidate() alone only replays the cache.
                state.backdropTick.value += 1f
                view.invalidate()
                if (!wasMoving) {
                    wasMoving = true
                    LiquidGlassModule.log(android.util.Log.INFO, "pager motion tick start")
                }
            } else if (wasMoving) {
                wasMoving = false
                LiquidGlassModule.log(android.util.Log.INFO, "pager motion tick end")
            }
            true
        }
        val listener = ViewTreeObserver.OnDrawListener {
            val pagerView = pager()
            if (pagerView == null || view.width <= 0 || !view.isShown
                || view.alpha == 0f || !pagerView.isShown) {
                // Nothing to show it on: taken afresh once there is again.
                captured = false
                recapturedLastFrame = false
                return@OnDrawListener
            }
            var stale = !captured || !recapturedLastFrame || pagerView.isDirty()
                    || pagerMoved(pagerView)
            if (!stale) {
                ViewGeom.unscaledScreenPos(view, probe)
                stale = probe[0] != capturedX || probe[1] != capturedY ||
                    ViewGeom.cumulativeScale(view) != capturedScale
            }
            if (stale) {
                ViewGeom.unscaledScreenPos(view, probe)
                capturedX = probe[0]
                capturedY = probe[1]
                capturedScale = ViewGeom.cumulativeScale(view)
                capturedScrollX = pagerView.scrollX
                capturedScrollY = pagerView.scrollY
                capturedTransX = pagerView.translationX
                capturedTransY = pagerView.translationY
                captured = true
                recapturedLastFrame = true
                state.backdropTick.value += 1f
                view.invalidate()
            } else {
                recapturedLastFrame = false
            }
        }
        view.viewTreeObserver.addOnPreDrawListener(preDraw)
        view.viewTreeObserver.addOnDrawListener(listener)
    }
}

/**
 * Draws the host app's live pages into the current canvas.
 *
 * <p>Glasmio calls backdrop callbacks in the consumer element's logical
 * pixels, origin at the element's top-left. [Backdrop] wants the screen
 * point that maps to the canvas origin, so the element's screen position is
 * resolved from the anchor view, and the region is grown by a margin because
 * the lens samples outside the element. The translate covers the canvas'
 * negative side, which the refraction band reaches into.
 */
private fun DrawScope.drawNativePage(
    anchor: View,
    elementLeft: Float,
    elementTop: Float,
    elementWidth: Float,
    elementHeight: Float,
    pager: ViewGroup?,
    night: Boolean,
    marginPx: Float,
) {
    val pagerView = pager ?: return
    val canvas = drawContext.canvas.nativeCanvas as? RecordingCanvas ?: return
    if (elementWidth <= 0f || elementHeight <= 0f) return
    val loc = IntArray(2)
    anchor.getLocationOnScreen(loc)
    val originX = loc[0] + elementLeft.roundToInt()
    val originY = loc[1] + elementTop.roundToInt()
    val margin = marginPx.roundToInt()
    canvas.save()
    canvas.translate(-margin.toFloat(), -margin.toFloat())
    Backdrop.draw(
        canvas, pagerView, night,
        originX - margin, originY - margin,
        elementWidth.roundToInt() + margin * 2,
        elementHeight.roundToInt() + margin * 2)
    canvas.restore()
}

/**
 * Replays the host's native tab row into the current recording canvas — the
 * lifted-copy source for the selection lens. Spec GlassBottomBar.kt:1108-1122:
 * the demo records a second, invisible tab row (alpha 0, recording only) whose
 * items carry the lens source scale, and feeds it to the lens as liftedContent
 * (:977). The host's tab content is native views, so the replay re-draws the
 * row's live views instead of recomposing Compose items.
 *
 * <p>Each visible tab is drawn scaled by [scale] around its own centre, the
 * port of the demo's per-item LocalLiquidTabScale injection
 * (GlassBottomBar.kt:139, :1273/:1308-1313, :1633-1640). The visible native
 * bar is never scaled (spec visibleTabContentScale, GlassBottomBar.kt:740-742):
 * the magnification exists only in this lens source copy.
 *
 * <p>The row's live views are handed over through the same ViewGroup.drawChild
 * trick [Backdrop.draw] uses for pages ([drawChildInto]); the tab row draws
 * after this overlay (the installer keeps the bar topmost), so the replay
 * reads the row's current display lists, and fresh glyphs arrive with the
 * next recording after an invalidation. Coordinates are the row's position
 * relative to [anchor] (the droplet ComposeView, whose top-left is the hidden
 * node's recording origin), matching [drawNativePage]'s convention.
 */
private fun DrawScope.drawNativeTabReplay(
    anchor: View,
    row: ViewGroup?,
    scale: Float,
) {
    val rowView = row ?: return
    if (rowView.width <= 0 || rowView.height <= 0) return
    val canvas = drawContext.canvas.nativeCanvas
    val rowLoc = IntArray(2)
    val anchorLoc = IntArray(2)
    rowView.getLocationOnScreen(rowLoc)
    anchor.getLocationOnScreen(anchorLoc)
    val dx = (rowLoc[0] - anchorLoc[0]).toFloat()
    val dy = (rowLoc[1] - anchorLoc[1]).toFloat()
    for (i in 0 until rowView.childCount) {
        val tab = rowView.getChildAt(i)
        if (tab.visibility != View.VISIBLE || tab.width <= 0 || tab.height <= 0) {
            continue
        }
        // Per-item scale around the tab's own centre: the tab keeps its slot
        // while its content grows, exactly as the demo's per-item
        // graphicsLayer scale does (GlassBottomBar.kt:1308-1313).
        val cx = tab.left + tab.width / 2f
        val cy = tab.top + tab.height / 2f
        canvas.save()
        canvas.translate(dx, dy)
        canvas.translate(cx, cy)
        canvas.scale(scale, scale)
        canvas.translate(-cx, -cy)
        drawChildInto(canvas, rowView, tab)
        canvas.restore()
    }
}

/** The floating pill: Glasmio's navigation glass around the app's own bar. */
@Composable
private fun PillGlass(
    state: GlasmioOverlayState,
    pager: () -> ViewGroup?,
) {
    val dark by state.dark
    val view = LocalView.current
    val density = LocalDensity.current
    val highlightScope = rememberCoroutineScope()
    // Spec (GlassBottomBar.kt:649-677, 1028): the surface carries an
    // interactive press highlight. Progress and position are fed from the
    // module's own press state and the selected tab centre; the library's
    // renderer draws the glow.
    val interactiveHighlight = remember { InteractiveHighlight(highlightScope) }
    GlasmioTheme(isDark = dark, appearance = GlassAppearance(glassDiffusion = state.glassDiffusion.value)) {
        val appearance = LocalGlassAppearance.current
        val colors = LocalGlassColors.current
        // Spec (GlassBottomBar.kt:429): the material context resolves the
        // adaptive dark presentation from backdrop luminance; the module's
        // uiMode/text probe stays as the environment-trait input.
        val materialContext = rememberGlassMaterialContext()
        // GlassBottomBar composes the navigation surface with
        // rememberNavigationInnerShadows(usesBackdrop, renderScale = 0.5f).
        val innerShadows =
            rememberNavigationInnerShadows(appearance.usesBackdrop, renderScale = 0.5f)
        val marginPx = with(density) { SAMPLE_MARGIN_DP.dp.toPx() }
        val page = rememberCanvasBackdrop {
            // Unconditional draw-scope read: registers the snapshot observer
            // that turns backdropTick writes into layer invalidation.
            state.backdropTick.value
            drawNativePage(
                anchor = view,
                elementLeft = 0f,
                elementTop = 0f,
                elementWidth = size.width,
                elementHeight = size.height,
                pager = pager(),
                night = dark,
                marginPx = marginPx,
            )
        }
        // Spec (GlassBottomBar.kt:436, 1026): the surface Box carries
        // layerBackdrop(ownBarBackdrop, reuseContent = true) under the glass
        // modifier, recording the rendered panel for the lens source.
        val ownBar = rememberLayerBackdrop()
        SideEffect { state.barSurfaceBackdrop.value = ownBar }
        // Glasmio's navigation surface: a true capsule tinted with the theme
        // container colour and the library's own inner shadows / shadow lift,
        // exactly as GlassBottomBar composes it. No hand-rolled radius or
        // drop-shadow.
        Box(
            Modifier
                .fillMaxSize()
                // The press puff is carried by the host View (DropletDragController
                // applies navigationPressScale to it), not by this layer.
                .layerBackdrop(ownBar, reuseContent = true)
                .navigationGlassBackground(
                    backdrop = page,
                    shape = { Capsule() },
                    containerColor = colors.container,
                    navigationMaterial = appearance.usesBackdrop,
                    innerShadows = innerShadows,
                    isDark = materialContext.isDark,
                    appearance = appearance,
                    pressProgressState = state.pressProgress,
                    sampleBackdrop = appearance.usesBackdrop,
                    materialContext = materialContext,
                )
                // Highlight over the glass surface, spec GlassBottomBar.kt:1028.
                .then(interactiveHighlight.highlightModifier(
                    progressProvider = { state.pressProgress.value },
                    positionProvider = { size ->
                        Offset(
                            state.dropletTranslationX.value + state.dropletWidth.value / 2f,
                            // The droplet's own centre, not size.height/2: robust
                            // against a re-pinned host whose height ≠ 58dp.
                            state.dropletTop.value + state.dropletHeight.value / 2f,
                        )
                    }))
                .then(if (DEBUG_EDGE) Modifier.border(6.dp, Color(0xFFFF00FF), Capsule()) else Modifier))
    }
}

/**
 * The selection indicator: Glasmio's navigation lens that follows the chosen
 * tab. Geometry and optics follow the library's indicator spec: a capsule at
 * the bar's 50dp item height (GlassBottomBar.kt itemHeight = 58dp surface
 * minus 2x4dp inset) with the refraction band faded in by press progress. The
 * lens refracts the bar panel recorded over the live page (spec sourceBackdrop,
 * GlassBottomBar.kt:438-441). At rest the app's own glyphs stay on top; during
 * a press the drag controller lifts this lens above the bar so its opaque
 * capsule covers them, as the demo's indicator does (last child,
 * GlassBottomBar.kt:1168-1188). Position is fed in from the Java springs.
 */
@Composable
private fun DropletGlass(
    state: GlasmioOverlayState,
    pager: () -> ViewGroup?,
    tabs: () -> ViewGroup?,
) {
    val dark by state.dark
    val view = LocalView.current
    val density = LocalDensity.current
    GlasmioTheme(isDark = dark, appearance = GlassAppearance(glassDiffusion = state.glassDiffusion.value)) {
        if (!state.dropletVisible.value) return@GlasmioTheme
        val appearance = LocalGlassAppearance.current
        // Spec (GlassBottomBar.kt:429): adaptive material context, same as the
        // pill. The two ComposeViews are siblings and cannot share one context
        // instance; at borderline luminance the pill and lens dark decisions
        // may briefly diverge, smoothed by the library's darkFraction spring.
        val materialContext = rememberGlassMaterialContext()
        val width = state.dropletWidth.value.san0()
        val height = state.dropletHeight.value.san0()
        val press = state.pressProgress.value.san0()
        // Read-side finite guards: a non-finite state value would throw inside
        // Compose sizes (roundToInt on NaN) and crash the host app.
        val tx = state.dropletTranslationX.value.san0() + state.flexOffsetX.value.san0()
        // Spec (GlassBottomBar.kt:1180-1183, GlassControls.kt:95): the lens
        // additive growth is gated by refraction support — on fallback devices
        // neither axis grows.
        val liftProgress = if (appearance.usesRefraction) press else 0f
        val marginPx = with(density) { SAMPLE_MARGIN_DP.dp.toPx() }
        // Spec: the resting lens spans its tab column, boundary edge 4dp inside
        // the surface (GlassBottomBar.kt:243-248). Lift adds +16dp per axis,
        // centred (GlassControls.kt:105-115), so at full lift the boundary edge
        // sits 4dp outside the surface — exactly the vertical overhang (50+16
        // against 58). The press puff scales surface and lens together
        // (indicatorBackdropLayerBlock, GlassBottomBar.kt:945-946), so it
        // cancels in the gap and no horizontal clearance solve is needed; the
        // old ~24dp solve made the horizontal overhang visibly wider than the
        // vertical one, and a flat over-inset hid it by shrinking both states.
        val addPx = with(density) { 16f.dp.toPx() } * liftProgress
        val liftPx = with(density) { BAR_LIFT_DP.dp.toPx() }
        val barWc = state.barWidth.value.coerceAtLeast(1f)
        val puffS = 1f + liftPx / barWc
        val addHp = addPx
        // Spec (GlassControls.kt:105-115): the layout bounds stay at the
        // resting size; the glass placeable is measured at the grown size and
        // placed centred, so it overhangs the bar symmetrically and keeps a
        // true circular capsule radius (no elliptical distortion).
        val effW = width + addHp
        val effH = height + addPx
        // Spec (GlassBottomBar.kt:944-948): the indicator layer stacks the
        // panel press scale — carried by the host View (DropletDragController) —
        // with the flex factors (state.dropletScaleX/Y). At rest flex is 1.
        if (DEBUG_EDGE) {
            val barHalf = barWc / 2f
            val barL = barHalf - barHalf * puffS
            val barR = barHalf + barHalf * puffS
            val lensCx = state.dropletTranslationX.value + width / 2f
            val lensL = (lensCx - effW / 2f) * puffS
            val lensR = (lensCx + effW / 2f) * puffS
            Log.d(
                "LGEO",
                "press=$press barW=$barWc w=$width effW=$effW " +
                    "tx=${state.dropletTranslationX.value} barL=$barL barR=$barR " +
                    "lensL=$lensL lensR=$lensR overhangL=${barL - lensL} overhangR=${lensR - barR}",
            )
        }
        val page = rememberCanvasBackdrop {
            // Unconditional draw-scope read: registers the snapshot observer
            // that turns backdropTick writes into layer invalidation.
            state.backdropTick.value
            drawNativePage(
                anchor = view,
                elementLeft = tx,
                elementTop = state.dropletTop.value,
                elementWidth = width,
                elementHeight = height,
                pager = pager(),
                night = dark,
                marginPx = marginPx,
            )
        }
        // Spec sourceBackdrop (GlassBottomBar.kt:438-441): the lens samples the
        // bar panel layer recorded over the page, so its frost and refraction
        // see panel-over-page exactly as the demo's lens does. Both ComposeViews
        // fill the same host bounds, so the recorded layer aligns with this one.
        val barPanel = state.barSurfaceBackdrop.value
        val lensSource = rememberCombinedBackdrop(page, barPanel ?: page)
        // Spec GlassBottomBar.kt:1108-1122: the hidden lens source copy. The demo
        // records a second, invisible tab row (alpha 0, recording only,
        // :1116-1117) whose items carry the lens source scale
        // lerp(1f, 1.16f, press) (LocalLiquidTabScale :139, :743-747, provided
        // at :1109-1110) and feeds it to the lens as liftedContent (:977). Here
        // the tab content is the host's native bar, so [drawNativeTabReplay]
        // re-draws the row's live views into the recording canvas instead of
        // recomposing Compose items. The visible side never scales: the native
        // bar keeps its glyphs at 1f (spec visibleTabContentScale :740-742).
        val tabsBackdrop = rememberLayerBackdrop()
        // The lens Box must NOT be the composition root: ComposeView measures the
        // root with the host's exact constraints, which overrides .size() and
        // stretches the lens to the whole bar. Wrap it in a filling parent so the
        // inner Box gets loose constraints and its .size() is honoured.
        Box(Modifier.fillMaxSize()) {
            // Hidden lens source copy: alpha 0 and a recording-only draw pass
            // (demo GlassBottomBar.kt:855-861, :1116-1117), so nothing of it
            // reaches the visible layer; the lens samples it as liftedContent.
            Box(
                Modifier
                    .fillMaxSize()
                    .alpha(0f)
                    .graphicsLayer {
                        // Unconditional draw-scope reads: every press frame
                        // invalidates this layer — and through it the recording
                        // below — so the replay re-captures at the current
                        // scale (spec GlassBottomBar.kt:743-747); the installer
                        // bumps tabRowEpoch when the row is rebound, so a
                        // refreshed topology is captured instead of a stale one.
                        state.pressProgress.value
                        state.tabRowEpoch.value
                    }
                    .then(remember(tabsBackdrop) {
                        Modifier
                            .layerBackdrop(tabsBackdrop)
                            .drawWithContent {
                                // Recording-only pass (demo GlassBottomBar.kt:
                                // 855-861): the content is drawn into the
                                // recording layer, never into the visible one.
                                if (drawContext.graphicsLayer === tabsBackdrop.graphicsLayer) {
                                    drawContent()
                                }
                            }
                    }),
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .drawWithContent {
                            // Unconditional draw-scope reads: the press progress
                            // and the row-rebind tick are observed here (the
                            // enclosing graphicsLayer layer wraps this draw), so
                            // a press frame or a rebound row re-runs the recording.
                            state.pressProgress.value
                            state.tabRowEpoch.value
                            drawNativeTabReplay(
                                anchor = view,
                                row = tabs(),
                                scale = lerp(
                                    1f,
                                    LENS_SOURCE_TAB_SCALE,
                                    state.pressProgress.value.san0(),
                                ),
                            )
                        },
                )
            }
            // Resting-size frame pinned to the lens slot; the grown glass inside
            // is centred so it overhangs the bar top+bottom symmetrically.
            Box(
                Modifier
                    .offset {
                        IntOffset(
                            // Spec (GlassBottomBar.kt:947-948): the indicator
                            // layer carries the flex drift on top of its slot.
                            tx.roundToInt(),
                            state.dropletTop.value.roundToInt())
                    }
                    .size(
                        width = with(density) { width.toDp() },
                        height = with(density) { height.toDp() }),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.requiredSize(
                        width = with(density) { effW.toDp() },
                        height = with(density) { effH.toDp() },
                    )
                        .then(if (DEBUG_EDGE) Modifier.border(5.dp, Color(0xFF00FF00), Capsule()) else Modifier)
                        .graphicsLayer {
                            scaleX = state.dropletScaleX.value.san1()
                            scaleY = state.dropletScaleY.value.san1()
                        }
                        // Spec indicator (GlassBottomBar.kt:963-997): a refraction
                        // lens over the lifted content when the device supports it,
                        // otherwise a flat 10% black/white tint lerped to the
                        // container. Not a navigationGlassBackground fill.
                        // The spec lifts tabsBackdrop - the recorded tab row - and
                        // the hidden replay copy above feeds it here (spec
                        // GlassBottomBar.kt:977). Its items carry the lens source
                        // scale lerp(1f, 1.16f, press) (spec :743-747): at rest
                        // (press 0) the copy coincides with the native glyphs the
                        // host bar keeps on top, and a held press grows it to 1.16
                        // inside the lens. The visible side never scales (spec
                        // visibleTabContentScale :740-742).
                        .drawPlainBackdrop(
                            backdrop =
                                if (appearance.usesRefraction) lensSource
                                else emptyBackdrop(),
                            shape = { Capsule() },
                            effects = {
                                if (appearance.usesRefraction) {
                                    nativeControlLens(
                                        style = NativeControlLensStyle.TabBarIndicator,
                                        liftProgress = liftProgress,
                                        isDark = materialContext.isDark,
                                        liftedContent = tabsBackdrop,
                                    )
                                }
                            },
                            onDrawSurface = {
                                if (!appearance.usesRefraction) {
                                    val base = if (materialContext.isDark) {
                                        Color.White.copy(alpha = 0.10f)
                                    } else {
                                        Color.Black.copy(alpha = 0.10f)
                                    }
                                    drawRect(base)
                                }
                            },
                        ))
            }
        }
    }
}
