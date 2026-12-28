package io.github.a23bc.liquidglass

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.FloatAnimationSpec
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFloatAnimationSpec
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import com.kyant.capsule.AbsoluteContinuousRoundedRectangle
import com.kyant.capsule.ContinuousRoundedRectangle
import com.kyant.shapes.Capsule
import io.github.neoruaa.glasmio.core.LocalGlassDimensions
import io.github.neoruaa.glasmio.glass.GlasmioToolbarActionGroup
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
import io.github.neoruaa.glasmio.glass.SkiaConvexShape
import io.github.neoruaa.glasmio.glass.navigationGlassDropShadow
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.neoruaa.glasmio.core.DefaultGlassDiffusion
import io.github.neoruaa.glasmio.core.GlassAppearance
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.core.normalizeGlassDiffusion
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.ui.GlasmioCard
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioNavigationBar
import io.github.neoruaa.glasmio.ui.GlasmioNavigationBarStyle
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import io.github.neoruaa.glasmio.ui.GlasmioSliderTrackConfiguration
import io.github.neoruaa.glasmio.ui.GlasmioTabItem
import androidx.compose.ui.unit.IntOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.keyframesWithSpline
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.overscroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import io.github.neoruaa.glasmio.core.LocalGlassContentColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.cbrt

/**
 * The module's standalone control surface: a replica of the Glasmio demo's
 * application shell — floating capsule tab bar, large titles, grouped cards —
 * with four tabs (home / target apps / settings / about). The transparency
 * adjustment lives in Settings as one row, copied from the demo's
 * LiquidGlassDemo.kt:639-687 slider row. The value is written to our own
 * SharedPreferences; SettingsProvider is the hook-side read bridge.
 */
private enum class Tab(val label: String) {
    Home("主页"),
    Targets("目标应用"),
    Settings("设置"),
    About("关于"),
}

@Composable
fun LiquidGlassApp() {
    val ctx = LocalContext.current
    var tab by remember { mutableStateOf(Tab.Home) }
    var dark by remember { mutableStateOf(false) }
    var diffusion by remember { mutableStateOf(readStoredDiffusion(ctx)) }
    var settingsOpen by remember { mutableStateOf(false) }
    val onDiffusionChange: (Float) -> Unit = { v ->
        // Demo parity (sample MainActivity.kt:212): equal reports (snap
        // wrapper near Default) must not re-enter the store hot path.
        if (v != diffusion) {
            diffusion = v
            writeStoredDiffusion(ctx, v)
        }
    }
    // r37 zero-lag transition state: flipped synchronously inside the click
    // handlers (same frame as settingsOpen), so scene blocker/scrim attach with
    // the slide instead of a LaunchedEffect frame or two later (device-verify-r37:
    // stray taps at +20ms slipped the lag window and slammed the slider).
    var transitioning by remember { mutableStateOf(false) }
    var coverDir by remember { mutableStateOf(true) }
    var physical by remember { mutableStateOf(0f) }
    var transitionGen by remember { mutableStateOf(0) }
    var physicalJob by remember { mutableStateOf<Job?>(null) }
    // r37e fix (consult-r37-code §2.6 + Glasmio §3.3-R1): app-level input-block
    // gate. 0=off, 1=block list scene, 2=block detail scene. Flipped synchronously
    // in the click handler and read inside the pointerInput handler coroutine only
    // (never during composition), so the always-attached blocker swallows stray
    // taps with zero recompose attach window.
    val blockDir = remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val screenWidthPx = LocalConfiguration.current.screenWidthDp * LocalDensity.current.density
    fun beginTransition(dir: Boolean) {
        coverDir = dir
        transitioning = true
        physical = 0f
        blockDir.value = blockDirCode(dir)
        transitionGen = transitionGen + 1
        val gen = transitionGen
        // Explicitly retire the previous sampler: an interrupted transition must
        // not leave a stale coroutine writing `physical` frames (code-review-r37
        // observation 3: FIFO write-order reliance made implicit).
        physicalJob?.cancel()
        physicalJob = scope.launch {
            val total = IosNavigationFloatSpring.getDurationNanos(0f, screenWidthPx, 0f)
            val start = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val elapsed = now - start
                if (elapsed >= 500_000_000L) break
                physical = iosNavigationPosition(elapsed.toFloat() / total, total)
            }
            if (gen == transitionGen) {
                physical = 0f
                transitioning = false
                blockDir.value = 0
            }
        }
    }
    GlasmioTheme(isDark = dark, appearance = GlassAppearance(glassDiffusion = diffusion)) {
        GlasmioBackdropHost(
            modifier = Modifier.fillMaxSize(),
            sampledContent = {
                PageBody(
                    dark = dark, tab = tab, settingsOpen = settingsOpen,
                    onSettingsOpen = { beginTransition(true); settingsOpen = true },
                    onBack = { beginTransition(false); settingsOpen = false },
                    onToggleDark = { dark = !dark },
                    diffusion = diffusion, onDiffusionChange = onDiffusionChange, sampled = true,
                    transitioning = transitioning, coverDir = coverDir, physical = physical,
                    blockDir = blockDir,
                )
            },
            overlayContent = {
                PageBody(
                    dark = dark, tab = tab, settingsOpen = settingsOpen,
                    onSettingsOpen = { beginTransition(true); settingsOpen = true },
                    onBack = { beginTransition(false); settingsOpen = false },
                    onToggleDark = { dark = !dark },
                    diffusion = diffusion, onDiffusionChange = onDiffusionChange, sampled = false,
                    transitioning = transitioning, coverDir = coverDir, physical = physical,
                    blockDir = blockDir,
                ) {
                    CanonicalTabBar(tab) { t ->
                        tab = t
                        if (t != Tab.Settings && settingsOpen) {
                            beginTransition(false)
                            settingsOpen = false
                        }
                    }
                }
            },
        )
    }
}

private val PagePadding = 20.dp
private val HeaderHeight = 48.dp

/** Replica of the library's iOS navigation slide spring (IosNavigationMotion.kt:26-64). */
private const val IosNavigationParallax = 0.3f
internal val IosNavigationOmega = 2.0 * PI / 0.3
internal val IosNavigationStiffness = (IosNavigationOmega * IosNavigationOmega).toFloat()

internal object IosNavigationFloatSpring : FloatAnimationSpec {
    private val duration = FloatSpringSpec(
        dampingRatio = 1f,
        stiffness = IosNavigationStiffness,
        visibilityThreshold = 1f,
    )

    override fun getValueFromNanos(playTimeNanos: Long, initialValue: Float, targetValue: Float, initialVelocity: Float): Float {
        val time = playTimeNanos.coerceAtLeast(0L) / 1e9
        val displacement = initialValue.toDouble() - targetValue
        val coefficient = initialVelocity + IosNavigationOmega * displacement
        return (targetValue + (displacement + coefficient * time) * exp(-IosNavigationOmega * time)).toFloat()
    }

    override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: Float, targetValue: Float, initialVelocity: Float): Float {
        val time = playTimeNanos.coerceAtLeast(0L) / 1e9
        val coefficient = initialVelocity + IosNavigationOmega * (initialValue.toDouble() - targetValue)
        return ((initialVelocity - IosNavigationOmega * coefficient * time) * exp(-IosNavigationOmega * time)).toFloat()
    }

    override fun getDurationNanos(initialValue: Float, targetValue: Float, initialVelocity: Float): Long =
        duration.getDurationNanos(initialValue, targetValue, initialVelocity)

    override fun getEndVelocity(initialValue: Float, targetValue: Float, initialVelocity: Float): Float = 0f
}

private object IosNavigationSlideSpring : FiniteAnimationSpec<IntOffset> {
    override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<IntOffset, V>): VectorizedFloatAnimationSpec<V> =
        VectorizedFloatAnimationSpec(IosNavigationFloatSpring)
}

/** Unnormalized critical spring sampled on the actual transition clock
 * (IosNavigationMotion.kt:66-72); drives the dim scrim phase-locked to the slide. */
internal fun iosNavigationPosition(fraction: Float, durationNanos: Long): Float {
    val clamped = fraction.coerceIn(0f, 1f)
    if (durationNanos <= 0L) return clamped
    val time = clamped * durationNanos / 1e9
    return (1.0 - (1.0 + IosNavigationOmega * time) * exp(-IosNavigationOmega * time)).toFloat()
}

/** The covered page travels thirty percent of its width (IosNavigationMotion.kt:86-87). */
internal fun iosParallaxOffset(widthPixels: Int, density: Float): Int =
    (widthPixels - (widthPixels / density * (1f - IosNavigationParallax)).roundToInt() * density).roundToInt()

/* r38 unit-test extraction: the gate/scrim arithmetic below was moved verbatim
 * out of beginTransition()'s click handler and the covered-scene painter (the
 * call sites now call these functions); only the computation moved, no semantic
 * change. Truth tables covered by TransitionGateTest. */

/** App-level input-block gate (consult-r37-code §2.6): 0=off, push blocks the
 *  list scene (1), pop blocks the detail scene (2). */
internal fun blockDirCode(push: Boolean): Int = if (push) 1 else 2

/** The scene's own block code: the open (detail) scene is 2, the covered list
 *  scene is 1; the always-attached blocker fires only when the gate equals it. */
internal fun sceneBlockCode(open: Boolean): Int = if (open) 2 else 1

/** Covered-scene dim (spec §4): push ramps 0→0.1 with the spring position, pop
 *  fades 0.1→0, settled or the top scene is 0 (NavDisplay:473-480). */
internal fun iosScrimAlpha(open: Boolean, transitioning: Boolean, coverDir: Boolean, physical: Float): Float =
    if (open || !transitioning) 0f
    else if (coverDir) physical * 0.1f
    else (1f - physical) * 0.1f

/** Device window corner radii, per corner, like the demo's corner mask
 * (GlasmioNavDisplay.kt:370-383): continuous rounded rectangle, convex-hulled at
 * the clip site via SkiaConvexShape so the clip skips masks during transitions. */
@Composable
private fun windowShape(): Shape {
    val view = LocalView.current
    val density = LocalDensity.current
    fun cornerDp(type: Int): Dp {
        val insets = view.rootWindowInsets
        val px: Int = if (insets != null) {
            try {
                insets.getRoundedCorner(type)?.radius ?: 0
            } catch (t: Throwable) {
                0
            }
        } else {
            0
        }
        return Dp(px.toFloat() / density.density)
    }
    val liveInsets = view.rootWindowInsets
    return remember(view, density, liveInsets) {
        AbsoluteContinuousRoundedRectangle(
            cornerDp(0),
            cornerDp(1),
            cornerDp(2),
            cornerDp(3),
        )
    }
}

/** Shared page geometry: sampled and overlay layers lay out identically. */
@Composable
private fun PageBody(
    dark: Boolean,
    tab: Tab,
    settingsOpen: Boolean,
    onSettingsOpen: () -> Unit,
    onBack: () -> Unit,
    onToggleDark: () -> Unit,
    diffusion: Float,
    onDiffusionChange: (Float) -> Unit,
    sampled: Boolean,
    transitioning: Boolean,
    coverDir: Boolean,
    physical: Float,
    blockDir: State<Int>,
    extra: (@Composable () -> Unit)? = null,
) {
    val density = LocalDensity.current
    val bg = if (dark) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)
    val text = if (dark) Color.White else Color.Black
    val secondary = if (dark) Color(0xFF98989F) else Color(0xFF6E6E73)
    // r37 port (spec scratch/r37-glassio-transition-spec.md): transitioning /
    // coverDir / physical arrive from LiquidGlassApp's zero-lag transition state
    // (flipped in the click handlers, same frame as settingsOpen); physical is
    // the critical-spring position on the linear transition clock so the dim
    // scrim stays phase-locked with the slide (NavDisplay:473-480;
    // IosNavigationMotion:66-72).
    Box(
        Modifier.fillMaxSize()
            .background(bg),
    ) {
        Column(Modifier.fillMaxSize()) {
            // Tab swap: plain crossfade of the whole page (sample MainActivity.kt:
            // 823-824 fadeIn togetherWith fadeOut), header included.
            Crossfade(targetState = tab, label = "tab", modifier = Modifier.weight(1f)) { t ->
                if (t == Tab.Settings) {
                    // r37 port: bare AnimatedContent replicating GlasmioNavDisplay's
                    // scene stack (spec §1-§4): spring slide + parallax, z-index
                    // +1/-1, per-scene shadow → corner clip → blockInput chain,
                    // dim scrim on the covered (lower-z) list scene only.
                    AnimatedContent(
                        targetState = settingsOpen,
                        label = "settings",
                        transitionSpec = {
                            val enter = targetState
                            ContentTransform(
                                slideInHorizontally(IosNavigationSlideSpring) { w ->
                                    if (enter) w else -iosParallaxOffset(w, density.density)
                                },
                                slideOutHorizontally(IosNavigationSlideSpring) { w ->
                                    if (enter) -iosParallaxOffset(w, density.density) else w
                                },
                                targetContentZIndex = if (enter) 1f else -1f,
                            )
                        },
                    ) { open ->
                        // Scene Box chain order per spec §1.3: shadow → clip →
                        // blockInput. Shadow and corner clip ride the top (moving)
                        // scene; the input blocker rides the exiting (non-input)
                        // scene (spec §3.3, allowNavigationMove false: no swipe-back).
                        val winShape = windowShape()
                        val mySceneCode = sceneBlockCode(open)
                        val shadowModifier =
                            if (transitioning && open) {
                                Modifier.navigationGlassDropShadow(
                                    shape = { winShape },
                                    cacheBlurResult = true,
                                    shadowRadius = 12.dp,
                                    shadowOffsetY = (-3).dp,
                                    shadowAlpha = 0.04f,
                                )
                            } else {
                                Modifier
                            }
                        val clipModifier =
                            if (transitioning && open) Modifier.clip(SkiaConvexShape(winShape)) else Modifier
                        // Always-attached blocker (consult-r37-code §2.6): the
                        // exiting scene is already composed before the transition
                        // starts, so a conditional mount would leave a ~0-30ms
                        // attach/hit-test window for stray taps (device-verify-r37d
                        // d1e forensics). The gate State is read inside the handler
                        // coroutine only; commit-at-down matches Glasmio §3.3-R1 (4).
                        val blockModifier =
                            Modifier.pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    if (blockDir.value == mySceneCode) {
                                        down.consume()
                                        do {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            event.changes.forEach { it.consume() }
                                        } while (event.changes.any { it.pressed })
                                    }
                                }
                            }
                        Box(
                            Modifier.fillMaxSize()
                                // Scene paints its own page background (demo pages
                                // carry theirs): without this the detail scene's
                                // transparent head band lets the dimmed covered list
                                // show through during push (device-verify-r37 head
                                // grey-band artifact, bisect A/B exonerated clip and
                                // shadow).
                                .background(bg)
                                .then(shadowModifier)
                                .then(clipModifier)
                                .then(blockModifier),
                        ) {
                            Column(
                                Modifier.fillMaxWidth()
                                    .statusBarsPadding()
                                    .padding(horizontal = PagePadding),
                            ) {
                                Spacer(Modifier.height(6.67.dp))
                                HeaderRow(dark, open, sampled, onBack, onToggleDark)
                                Spacer(Modifier.height(12.dp))
                                BasicText(
                                    text = if (open) "Liquid Glass" else t.label,
                                    modifier = Modifier.offset(y = (-4.67).dp).padding(horizontal = 4.dp, vertical = 6.dp),
                                    style = IosTypography.largeTitle.copy(fontWeight = FontWeight.Bold, color = text),
                                )
                                Spacer(Modifier.height(20.dp))
                                if (open) {
                                    HeroBlock(dark)
                                    Spacer(Modifier.height(20.dp))
                                    DiffusionCard(value = diffusion, onValue = onDiffusionChange)
                                } else {
                                    // Settings is a list of items; the diffusion adjustment is one row.
                                    GlasmioGroupedList(Modifier.fillMaxWidth()) {
                                        GlasmioListRow(
                                            title = "液态玻璃通透调节",
                                            // Demo row (sample MainActivity.kt:2032-2045):
                                            // no leading icon; value label as trailing
                                            // text with the disclosure chevron alongside.
                                            trailing = {
                                                BasicText(
                                                    diffusionLabel(diffusion),
                                                    style = IosTypography.body.copy(color = secondary),
                                                )
                                            },
                                            showDisclosure = true,
                                            showTopSeparator = false,
                                            onClick = onSettingsOpen,
                                        )
                                    }
                                }
                            }
                            // Covered-scene dim (spec §4): lower-z (list) scene only;
                            // spring-position progress keeps it phase-locked with the
                            // slide: push ramps 0→0.1, pop fades 0.1→0, settled 0.
                            val scrimAlpha = iosScrimAlpha(open, transitioning, coverDir, physical)
                            Box(
                                Modifier.matchParentSize()
                                    .graphicsLayer { alpha = scrimAlpha }
                                    .background(Color.Black),
                            )
                        }
                    }
                } else {
                    Column(
                        Modifier.fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = PagePadding),
                    ) {
                        Spacer(Modifier.height(6.67.dp))
                        HeaderRow(dark, false, sampled, onBack, onToggleDark)
                        Spacer(Modifier.height(12.dp))
                        BasicText(
                            text = t.label,
                            modifier = Modifier.offset(y = (-4.67).dp).padding(horizontal = 4.dp, vertical = 6.dp),
                            style = IosTypography.largeTitle.copy(fontWeight = FontWeight.Bold, color = text),
                        )
                        Spacer(Modifier.height(20.dp))
                        TabContent(t, text, secondary)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            extra?.invoke()
        }
    }
}

@Composable
private fun HeaderRow(dark: Boolean, settingsOpen: Boolean, sampled: Boolean, onBack: () -> Unit, onToggleDark: () -> Unit) {
    val fg = if (dark) Color.White else Color.Black
    Row(
        Modifier.fillMaxWidth().height(HeaderHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (settingsOpen) {
            // Glass lenses live only in the overlay copy: a GlassSurface inside the
            // host's sampled content draws the recorded backdrop layer whose
            // recording also contains it, which makes hwui recurse forever
            // (RenderNode::prepareTreeImpl self-cycle). r27's spacer-only sampled
            // header is the proven workaround.
            if (!sampled) {
                GlasmioIconButton(onClick = onBack) {
                    // Demo back ink sits 8px left of the disc center (optical leading
                    // inset measured on s3); 21dp slot matches its 41x73 ink.
                    SfIcon(
                        "chevron.left",
                        contentDescription = "返回",
                        size = 21.dp,
                        tint = fg,
                        modifier = Modifier.offset(x = (-1.83).dp),
                    )
                }
            } else {
                Spacer(Modifier.size(HeaderHeight))
            }
        } else {
            Spacer(Modifier.size(HeaderHeight))
        }
        Spacer(Modifier.weight(1f))
        if (!sampled) {
            // Sample appearance.toggle (MainActivity.kt:559-562): moon / sun.max.
            GlasmioIconButton(onClick = onToggleDark) {
                SfIcon(if (dark) "sun.max" else "moon", contentDescription = "切换暗色", size = 24.dp, tint = fg)
            }
        } else {
            Spacer(Modifier.size(HeaderHeight))
        }
    }
}

/** Hero card: replica of the demo's LiquidGlassPreviewCard (LiquidGlassDemo.kt:184-474). */
@Composable
private fun HeroBlock(dark: Boolean) {
    val colors = LocalGlassColors.current
    val cardBackground = if (dark) Color(0xFF211F1C) else Color(0xFFE8E4DE)
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val searchHeight = LocalGlassDimensions.current.iconButtonSize
    val haptic = LocalHapticFeedback.current
    // r38 cycle-2 (lead ruling (A); spec scratch/r38-glassio-feedback-spec.md §E.1/§E.3):
    // the article scroll carrier is the demo-literal native two-layer structure — the
    // host Box owns Modifier.scrollable(state, Vertical, overscrollEffect = bridge,
    // reverseDirection = true) (LiquidGlassDemo.kt:332-337) and the inner Column is the
    // shared-state viewport (.overscroll + .verticalScroll(enabled = false), demo
    // :344/:351), so the native drag detector + foundation fling reproduce the demo
    // inertia (spec E.1.3/E.1.4). The r38 cycle-1 manual drag/fling loop and its
    // velocity tracking are deleted. The ruling-(a) inner-driver variant was tried and
    // rejected by device measurement (enabled scrollable on the inner Column: scroll
    // translation never rendered + maxValue = Int.MAX_VALUE; wrapper variant identical
    // — archived in HANDOVER). Control-drag article stillness (r28/r30 user-confirmed
    // convention) is kept by the consume-style band gate in the observation layer
    // (host-local 0.78h-0.97h): under the host driver the ancestor scrollable would
    // otherwise scroll under a control drag (spec E.1.3:655), so the band consumes
    // moves on the Main pass (r38 cycle-3 F1; the ignoreCardGesture branch keeps
    // Initial) instead of the cycle-1 own-but-don't-consume band.
    // The demo's launch fade/peek is still not replayed (grey-block evidence:
    // scratch/verify_r28 e04-e06).
    var bottomOverscrollPx by remember { mutableFloatStateOf(0f) }
    var touchPullPx by remember { mutableFloatStateOf(0f) }
    var isTouchingCard by remember { mutableStateOf(false) }
    var overscrollGeneration by remember { mutableIntStateOf(0) }
    var ignoreCardGesture by remember { mutableStateOf(false) }
    var oakRidgeUnlocked by remember { mutableStateOf(false) }
    var lockedScrollEnd by remember { mutableIntStateOf(0) }
    var imageReveal by remember { mutableFloatStateOf(0f) }
    var cursorVisible by remember { mutableStateOf(true) }

    val windowHeight = LocalWindowInfo.current.containerDpSize.height
    val overscrollExtentPx = with(density) { windowHeight.toPx() }
    val fullRevealPullPx = with(density) { 240.dp.toPx() }
    val revealedCharCount by remember(overscrollExtentPx, fullRevealPullPx) {
        derivedStateOf {
            if (oakRidgeUnlocked) {
                OakRidgeSecret.length
            } else if (bottomOverscrollPx <= 0f || overscrollExtentPx <= 0f) {
                0
            } else {
                // Invert the page effect's drag curve only to map its rebound back to letters.
                val remaining = (1f - 3f * bottomOverscrollPx / overscrollExtentPx).coerceAtLeast(0f)
                val pull = overscrollExtentPx * (1f - cbrt(remaining))
                (pull / fullRevealPullPx * OakRidgeSecret.length).toInt()
                    .coerceIn(0, OakRidgeSecret.lastIndex)
            }
        }
    }

    val onEdgeDrag by rememberUpdatedState<(Float) -> Unit> { delta ->
        if (scrollState.canScrollForward) {
            touchPullPx = 0f
        } else if (isTouchingCard && !oakRidgeUnlocked && delta != 0f) {
            val characterDistance = fullRevealPullPx / OakRidgeSecret.length
            val previousCount = (touchPullPx / characterDistance).toInt()
            touchPullPx = (touchPullPx + delta).coerceAtLeast(0f)
            if (touchPullPx >= fullRevealPullPx) {
                lockedScrollEnd = scrollState.maxValue
                ignoreCardGesture = true
                oakRidgeUnlocked = true
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            } else if ((touchPullPx / characterDistance).toInt() > previousCount) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
    }
    // Demo :243-246 takes the effect from LocalPageOverscrollFactory ?: LocalOverscrollFactory
    // (the sample page sits inside GlasmioNavigationScaffold's GlasmioOverscrollHost). This
    // port has no scaffold page host and no scaffold dependency, so the card owns its own
    // standalone port of the library physics (OverscrollBridge.kt, verbatim constants)
    // wrapped in the demo's PreviewOverscroll; overscrollGeneration rebuilds it after the
    // unlock transfer (demo :244/:289).
    val cardOverscroll = remember(overscrollGeneration) {
        PreviewOverscroll(GlasmioOverscrollEffect()) { delta -> onEdgeDrag(delta) }
    }

    // Blinking Apple-Intelligence-style cursor while OakRidge text is visible (demo :269-281).
    LaunchedEffect(revealedCharCount > 0, oakRidgeUnlocked) {
        if (revealedCharCount == 0 || oakRidgeUnlocked) {
            cursorVisible = false
            return@LaunchedEffect
        }
        cursorVisible = true
        delay(500L)
        while (true) {
            delay(300L)
            cursorVisible = !cursorVisible
        }
    }

    // Unlock transfer (demo :283-303): elastic offset -> real scroll, generation rebuild,
    // then the 420ms reveal tween moves the article to the image while fading it in.
    LaunchedEffect(oakRidgeUnlocked) {
        if (oakRidgeUnlocked) {
            snapshotFlow { scrollState.maxValue }.first { it > lockedScrollEnd }
            scrollState.scroll(MutatePriority.PreventUserInput) {
                // Transfer the elastic offset to real scroll before moving the image into view.
                scrollBy(bottomOverscrollPx.roundToInt().toFloat())
                overscrollGeneration++
                val remaining = (scrollState.maxValue - scrollState.value).toFloat()
                var scrolled = 0f
                animate(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = tween(420, easing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)),
                ) { progress, _ ->
                    scrolled += scrollBy(remaining * progress - scrolled)
                    imageReveal = progress
                }
                scrollBy((scrollState.maxValue - scrollState.value).toFloat())
            }
        }
    }

    GlasmioBackdropHost(
        modifier = Modifier
            .fillMaxWidth()
            .height(360.dp)
            .clip(ContinuousRoundedRectangle(32.dp))
            .background(cardBackground)
            // Demo touch-observation layer (LiquidGlassDemo.kt:311-330): tracks card
            // touches for the OakRidge pull, and swallows in-band control-drag moves
            // (see the band gate below) and — while the unlocked reveal is in flight
            // — moves anywhere on the card; otherwise consumes nothing here: the
            // host scrollable owns the article gesture and the overlay controls own
            // theirs through the sibling hit path, each with its own ownership.
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    ignoreCardGesture = oakRidgeUnlocked && imageReveal < 1f
                    touchPullPx = 0f
                    isTouchingCard = true
                    // r38 cycle-3 band gate (lead ruling (A) + F1 rework): under the
                    // demo-literal host scrollable driver the ancestor scrollable
                    // would otherwise scroll the article under a control drag (r28/r30
                    // stillness convention), so a down inside the controls band
                    // (host-local 0.78h-0.97h, the cycle-1 band) consumes the drag's
                    // moves. Consumption happens on the Main pass, not Initial: Main
                    // dispatches child-first, so the overlay control's drag inspector
                    // (deeper node) processes each move before this layer consumes it
                    // and the lens stretch stays alive, while the ancestor scrollable
                    // still skips consumed moves. cycle-2 consumed on Initial, which
                    // starved the inspector and collapsed the stretch on the first
                    // consumed move (device criterion: hold-frame capsule diff 20.04 /
                    // filter-button 56.43 vs in-band drag mid-frame 0.00). The up
                    // event is never consumed: it would starve the overlay clickable's
                    // release pass and kill in-band taps (c2 egg jump forensics). The
                    // slider (a sibling card, outside this host) keeps its own
                    // horizontal-control gesture and vertical yield.
                    val inBand = down.position.y >= size.height * 0.78f && down.position.y <= size.height * 0.97f
                    try {
                        while (currentEvent.changes.any { it.pressed }) {
                            val initial = awaitPointerEvent(PointerEventPass.Initial)
                            if (ignoreCardGesture) {
                                initial.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (inBand) {
                                val main = awaitPointerEvent(PointerEventPass.Main)
                                main.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                            awaitPointerEvent(PointerEventPass.Final)
                        }
                    } finally {
                        isTouchingCard = false
                    }
                }
            }
            .nestedScroll(cardOverscroll.boundary)
            .scrollable(
                state = scrollState,
                orientation = Orientation.Vertical,
                overscrollEffect = cardOverscroll,
                reverseDirection = true,
            ),
        sampledContent = {
            // The demo hero is Apple's Apple Park photo (Apple terms: not
            // redistributable); these are our own generated stand-ins
            // (scratch/make_hero.py, make_hero2.py; the OakRidge reveal image is
            // scratch/make_clarus.py — original programmatic art, no Apple asset).
            Column(
                Modifier.fillMaxSize()
                    .background(cardBackground)
                    .overscroll(cardOverscroll)
                    .onGloballyPositioned { viewport ->
                        val parent = viewport.parentLayoutCoordinates
                        if (parent != null) {
                            bottomOverscrollPx = (-parent.localPositionOf(viewport, Offset.Zero).y).coerceAtLeast(0f)
                        }
                    }
                    .verticalScroll(scrollState, overscrollEffect = null, enabled = false),
            ) {
                Image(
                    painter = painterResource(R.drawable.glass_preview_apple_park),
                    contentDescription = "Apple Park",
                    alignment = AbsoluteAlignment.CenterRight,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(316.dp),
                )
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Spacer(Modifier.height(20.dp))
                    BasicText(
                        "Welcome to Apple Park",
                        style = IosTypography.title1.copy(fontWeight = FontWeight.Bold, color = colors.content),
                    )
                    Spacer(Modifier.height(2.dp))
                    BasicText(
                        "Cupertino, California",
                        style = IosTypography.title1.copy(color = colors.secondaryContent),
                    )
                    Spacer(Modifier.height(10.dp))
                    BasicText(
                        "Learn about the design and history of Apple Park, and discover its unique nature and beauty.",
                        style = IosTypography.subheadline.copy(color = colors.content),
                    )
                    Spacer(Modifier.height(20.dp))
                    HeroSection(
                        "The Architecture",
                        "Apple Park was made for walking and exploring. The innovative design elements emphasize openness and connection to nature.",
                        R.drawable.glass_preview_architecture, 1616f / 1080f, colors.content, false,
                    )
                    Spacer(Modifier.height(20.dp))
                    HeroSection(
                        "The Pond",
                        "With gently lapping waves and a surrounding of trees, it’s one of the most serene spots on campus.",
                        R.drawable.glass_preview_pond, 1620f / 1080f, colors.content, false,
                    )
                    Spacer(Modifier.height(20.dp))
                    HeroSection(
                        "The Rainbow",
                        "One of the most iconic features of Apple Park, the Rainbow brings much joy to all who experience it.",
                        R.drawable.glass_preview_rainbow, 1614f / 1803f, colors.content, true,
                    )
                }
                // OakRidge reveal image (demo :417-430): unlocked by the bottom pull;
                // alpha + translationY ride the 420ms reveal tween. The image is our own
                // programmatic stand-in (scratch/make_clarus.py) — Apple's clarus photo is
                // not redistributable (spec E.3.7).
                if (oakRidgeUnlocked) {
                    Spacer(Modifier.height(20.dp))
                    Image(
                        painter = painterResource(R.drawable.glass_preview_clarus),
                        contentDescription = "Moof!",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(360.dp).graphicsLayer {
                            alpha = imageReveal
                            translationY = 24.dp.toPx() * (1f - imageReveal)
                        },
                    )
                } else {
                    Spacer(Modifier.height(searchHeight + 20.dp + 20.dp))
                }
            }
        },

        overlayContent = {
            Row(
                Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                GlasmioToolbarActionGroup {
                    GlasmioIconButton(onClick = {}) {
                        SfIcon("line.3.horizontal.decrease", "Filter")
                    }
                }
                GlassSurface(
                    modifier = Modifier.weight(1f).height(searchHeight),
                    shape = Capsule(),
                    material = NavigationGlassMaterial.RegularMedium,
                    contentAlignment = Alignment.CenterStart,
                    // Demo :452-461: after the OakRidge unlock the search capsule scrolls
                    // the article to the reveal image (tween 650); before the unlock the
                    // demo capsule is a press-feedback no-op.
                    onClick = {
                        if (oakRidgeUnlocked) {
                            scope.launch {
                                scrollState.animateScrollTo(
                                    scrollState.maxValue,
                                    tween(durationMillis = 650),
                                )
                            }
                        }
                    },
                ) {
                    OakRidgeRevealField(
                        revealedCount = revealedCharCount,
                        playEntrance = oakRidgeUnlocked,
                        cursorVisible = cursorVisible,
                        contentColor = LocalGlassContentColor.current ?: colors.content,
                        modifier = Modifier.padding(start = 11.dp, end = 10.dp),
                    )
                }
            }
        },
    )
}

/** Demo article section (LiquidGlassDemo.kt:476-512). */
@Composable
private fun HeroSection(
    title: String,
    description: String,
    imageRes: Int,
    aspectRatio: Float,
    contentColor: Color,
    scaleCropBleed: Boolean,
) {
    Column(Modifier.fillMaxWidth()) {
        Image(
            painter = painterResource(imageRes),
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .clip(ContinuousRoundedRectangle(18.dp))
                .then(if (scaleCropBleed) Modifier.graphicsLayer { scaleX = 1.03f; scaleY = 1.03f } else Modifier),
        )
        Spacer(Modifier.height(20.dp))
        BasicText(title, style = IosTypography.headline.copy(fontWeight = FontWeight.Bold, color = contentColor))
        Spacer(Modifier.height(4.dp))
        BasicText(description, style = IosTypography.subheadline.copy(color = contentColor))
    }
}

// OakRidge easter egg (lead decision D4; demo constants LiquidGlassDemo.kt:75-87,
// spec scratch/r38-glassio-feedback-spec.md §E.3): pull the article past its bottom
// edge to reveal the secret letters, then long-pull to unlock the reveal image.
private const val OakRidgeSecret = "Moof!"
private const val OakRidgeLetterStaggerMillis = 67
private const val OakRidgeLetterBounceMillis = 680
private const val OakRidgeLetterLiftDp = 10f
private val OakRidgeLetterColors = listOf(
    Color(0xFF4085FF),
    Color(0xFF6B3DE6),
    Color(0xFFB333A6),
    Color(0xFFE0406B),
    Color(0xFFFF6B38),
)

/** Demo reveal field (LiquidGlassDemo.kt:515-555): search placeholder -> letters + cursor. */
@Composable
private fun OakRidgeRevealField(
    revealedCount: Int,
    playEntrance: Boolean,
    cursorVisible: Boolean,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SfIcon(
            "magnifyingglass", null,
            modifier = Modifier.width(20.dp),
            size = 16.dp,
            tint = contentColor,
            weight = FontWeight.Medium,
        )
        Spacer(Modifier.width(4.dp))
        if (revealedCount <= 0) {
            BasicText(
                text = "Search",
                style = IosTypography.body.copy(
                    color = LocalGlassColors.current.tertiaryContent,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                for (index in 0 until revealedCount.coerceAtMost(OakRidgeSecret.length)) {
                    OakRidgeLetter(
                        index = index,
                        color = contentColor,
                        playEntrance = playEntrance,
                    )
                }
                OakRidgeCursor(visible = cursorVisible)
            }
        }
    }
}

/** Demo letter entrance (LiquidGlassDemo.kt:557-619): stagger 67ms, color keyframes
 *  820ms {0@35, 1@150, 1@630}, scale/bounce keyframesWithSpline 680ms. BasicText stands
 *  in for material3 Text (the port's convention); 'density' here is the
 *  GraphicsLayerScope Float density member (bounce dp -> px, as in the demo). */
@Composable
private fun OakRidgeLetter(
    index: Int,
    color: Color,
    playEntrance: Boolean,
) {
    val colorProgress = remember { Animatable(0f) }
    val bounceOffsetY = remember { Animatable(0f) }
    val scale = remember { Animatable(1f) }
    LaunchedEffect(playEntrance) {
        if (playEntrance) {
            delay(index * OakRidgeLetterStaggerMillis.toLong())
            launch {
                colorProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = keyframes {
                        durationMillis = 820
                        0f at 35
                        1f at 150
                        1f at 630
                    },
                )
            }
            launch {
                scale.animateTo(
                    targetValue = 1f,
                    animationSpec = keyframesWithSpline {
                        durationMillis = OakRidgeLetterBounceMillis
                        1.15f at 165
                        1.15f at 240
                        1f at 350
                        0.94f at 420
                        1f at 585
                    },
                )
            }
            bounceOffsetY.animateTo(
                targetValue = 0f,
                animationSpec = keyframesWithSpline {
                    durationMillis = OakRidgeLetterBounceMillis
                    -2.2f at 50
                    -9.6f at 150
                    -OakRidgeLetterLiftDp at 185
                    -9.6f at 250
                    0.3f at 350
                    3f at 450
                    1.6f at 560
                },
            )
        }
    }
    BasicText(
        text = OakRidgeSecret[index].toString(),
        style = IosTypography.body.copy(color = lerp(color, OakRidgeLetterColors[index], colorProgress.value)),
        maxLines = 1,
        modifier = Modifier.graphicsLayer {
            translationY = bounceOffsetY.value * density
            scaleX = scale.value
            scaleY = scale.value
        },
    )
}

/** Demo cursor (LiquidGlassDemo.kt:621-636): 2x18dp accent capsule, 150ms alpha tween. */
@Composable
private fun OakRidgeCursor(visible: Boolean) {
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = 150),
        label = "oakRidgeCursorAlpha",
    )
    Box(
        modifier = Modifier
            .padding(start = 1.dp)
            .size(width = 2.dp, height = 18.dp)
            .alpha(alpha)
            .clip(Capsule())
            .background(LocalGlassColors.current.accent),
    )
}

@Composable
private fun DiffusionCard(value: Float, onValue: (Float) -> Unit) {
    Column {
        // Demo page carries no caption under the slider card (LiquidGlassDemo.kt:159-180).
        GlasmioCard(Modifier.fillMaxWidth()) {
            DiffusionSliderRow(
                value = value,
                // Upstream HEAD removed the detent snap wrapper (LiquidGlassDemo.kt
                // :169-176 direct binding + finished commit): onValueChange passes
                // through unwrapped; the dwell magnet is library-side Scale.drag
                // hysteresis and stays untouched. allowsTickValuesOnly=false keeps
                // r30 track-tap takeover and no value lock; the drag hot path stays
                // async (apply()). Note vs HEAD: 0.1.7 under continuouslyUpdates
                // rests the thumb at the finger position on release (no pull-back),
                // unlike HEAD's magnet-window snap (c3 REPORT note).
                onValueChange = onValue,
                onValueChangeFinished = {},
            )
        }
    }
}

@Composable
private fun TabContent(tab: Tab, text: Color, secondary: Color) {
    when (tab) {
        Tab.Home -> {
            val ctx = LocalContext.current
            GlasmioCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    BasicText("版本", style = TextStyle(color = secondary, fontSize = 13.sp))
                    BasicText("v" + packageVersionName(ctx), style = TextStyle(color = text, fontSize = 17.sp))
                    BasicText("宿主检测", style = TextStyle(color = secondary, fontSize = 13.sp))
                    BasicText(
                        "微信 " + installState(ctx, "com.tencent.mm") + " · QQ " + installState(ctx, "com.tencent.mobileqq"),
                        style = TextStyle(color = text, fontSize = 17.sp),
                    )
                    BasicText(
                        "玻璃底栏由模块注入宿主；启用与作用域见 LSPosed 模块列表。",
                        style = TextStyle(color = secondary, fontSize = 13.sp),
                    )
                }
            }
        }
        Tab.Targets -> {
            val ctx = LocalContext.current
            GlasmioCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (pair in listOf("com.tencent.mm" to "微信", "com.tencent.mobileqq" to "QQ")) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                BasicText(pair.second, style = TextStyle(color = text, fontSize = 17.sp))
                                BasicText(pair.first, style = TextStyle(color = secondary, fontSize = 13.sp))
                            }
                            BasicText(
                                installState(ctx, pair.first) + " · 作用域已声明",
                                style = TextStyle(color = secondary, fontSize = 13.sp),
                            )
                        }
                    }
                }
            }
        }
        Tab.Settings -> Unit
        Tab.About -> {
            // Demo AboutDemo pattern: grouped list rows, links open externally.
            val ctx = LocalContext.current
            val uri = LocalUriHandler.current
            GlasmioGroupedList(Modifier.fillMaxWidth()) {
                GlasmioListRow(
                    title = "Liquid Glass 模块",
                    detail = "v" + packageVersionName(ctx),
                    showTopSeparator = false,
                )
                GlasmioListRow(
                    title = "上游 GitHub",
                    onClick = { uri.openUri("https://github.com/liuran001/WeChat-LiquidGlass") },
                )
                GlasmioListRow(
                    title = "玻璃实现 Glasmio 0.1.7",
                    onClick = { uri.openUri("https://github.com/NEORUAA/Glasmio") },
                )
                GlasmioListRow(
                    title = "许可 GPL-3.0",
                    onClick = { uri.openUri("https://www.gnu.org/licenses/gpl-3.0.html") },
                )
            }
        }
    }
}

/** The canonical Glasmio bottom navigation bar (glasmio-ui GlassBottomBar.kt), portrait style. */
@Composable
private fun CanonicalTabBar(tab: Tab, onSelect: (Tab) -> Unit) {
    val compactProgress = remember { mutableStateOf(0f) }
    val items = remember(tab) {
        // Sample sampleTabItems (MainActivity.kt:766-770): filled variant when selected.
        listOf(
            GlasmioTabItem(Tab.Home, Tab.Home.label, if (tab == Tab.Home) SfSymbol.HouseFilled else SfSymbol.House),
            GlasmioTabItem(Tab.Targets, Tab.Targets.label, SfSymbol.Layers),
            GlasmioTabItem(Tab.Settings, Tab.Settings.label, SfSymbol.Gearshape),
            GlasmioTabItem(Tab.About, Tab.About.label, SfSymbol.InfoCircle),
        )
    }
    Box(
        Modifier.fillMaxWidth()
            .padding(horizontal = PagePadding)
            .navigationBarsPadding()
            .padding(bottom = 8.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        GlasmioNavigationBar(
            items = items,
            selectedKey = tab,
            onSelected = onSelect,
            onExpand = {},
            compactProgress = compactProgress,
            compactSize = 48.dp,
            modifier = Modifier.fillMaxWidth(),
            style = GlasmioNavigationBarStyle.Portrait,
        )
    }
}

@Composable
private fun DiffusionSliderRow(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    // Demo stepped styling (LiquidGlassDemo.kt:647-656/671-678): tick dots with
    // allowsTickValuesOnly=false keep values continuous (no detent lock; r30
    // track-tap takeover survives). Upstream HEAD dropped the 0.5 detent snap
    // wrapper (HEAD LiquidGlassDemo.kt:169-176 direct binding), so onValueChange
    // passes through unwrapped; the near-tick dwell magnet is library-side
    // Scale.drag hysteresis (TrackConfiguration.kt:101-112), identical in demo
    // and unchanged here (c3 scope: wrapper removal only).
    val track = remember {
        GlasmioSliderTrackConfiguration(
            ticks = listOf(
                GlasmioSliderTrackConfiguration.Tick(0f, "Clear"),
                GlasmioSliderTrackConfiguration.Tick(DefaultGlassDiffusion, "Default"),
                GlasmioSliderTrackConfiguration.Tick(1f, "Tinted"),
            ),
            allowsTickValuesOnly = false,
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DiffusionEndpoint(symbol = "capsule.on.rectangle.liquid.glass", description = "Clear", onClick = { onValueChange(0f) })
        GlasmioSlider(
            value = normalizeGlassDiffusion(value),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            trackConfiguration = track,
            modifier = Modifier.weight(1f).fillMaxHeight()
                .semantics { contentDescription = "Liquid Glass Diffusion" },
        )
        DiffusionEndpoint(symbol = "capsule.on.rectangle.fill", description = "Tinted", onClick = { onValueChange(1f) })
    }
}

@Composable
private fun DiffusionEndpoint(symbol: String, description: String, onClick: () -> Unit) {
    // Demo endpoint (LiquidGlassDemo.kt:689-716): SF icon with its own touch-target override.
    val viewConfiguration = LocalViewConfiguration.current
    val iconViewConfiguration = remember(viewConfiguration) {
        object : ViewConfiguration by viewConfiguration {
            override val minimumTouchTargetSize = DpSize(22.dp, 22.dp)
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides iconViewConfiguration) {
        SfIcon(
            systemName = symbol,
            contentDescription = description,
            modifier = Modifier.clickable(
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
            // Demo endpoints read as secondary label grey (Black alpha .58 on the
            // white card = rgb 107), not full content black; demo:716 also sets
            // a Medium glyph weight on the endpoint icons.
            tint = LocalGlassColors.current.secondaryContent,
            size = 22.dp,
            weight = FontWeight.Medium,
        )
    }
}

/** Demo label semantics (LiquidGlassDemo.kt:134-142). */
private fun diffusionLabel(value: Float): String {
    val d = normalizeGlassDiffusion(value)
    return when {
        abs(d - DefaultGlassDiffusion) < 0.025f -> "Default"
        d <= 0.15f -> "Clear"
        d >= 0.85f -> "Tinted"
        else -> "${(d * 100f).roundToInt()}%"
    }
}

private const val STORE = "lg_ui_cfg"

private fun readStoredDiffusion(ctx: Context): Float = normalizeGlassDiffusion(
    ctx.getSharedPreferences(STORE, Context.MODE_PRIVATE).getFloat("glassDiffusion", 0.5f),
)

private fun writeStoredDiffusion(ctx: Context, value: Float) {
    // Demo parity (sample DemoPreferences.kt:31): async apply() — a synchronous
    // commit() on the slider drag hot path stalls the main thread per event and
    // freezes drag-follow (r38 item6 root cause, consult-r37-glassio).
    ctx.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().putFloat("glassDiffusion", value).apply()
}

private fun packageVersionName(ctx: Context): String = try {
    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
} catch (t: Throwable) {
    ""
}

private fun installState(ctx: Context, pkg: String): String = try {
    ctx.packageManager.getPackageInfo(pkg, 0)
    "已安装"
} catch (t: Throwable) {
    "未安装"
}