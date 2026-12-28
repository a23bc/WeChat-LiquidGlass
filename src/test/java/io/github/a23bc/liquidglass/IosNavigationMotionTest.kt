package io.github.a23bc.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

/**
 * r38 item 1 group A: the iOS navigation motion math ported from Glasmio's
 * IosNavigationMotion.kt:26-87 (spec source:
 * scratch/Glasmio-0.1.7-research/glasmio-scaffold/src/main/java/io/github/
 * neoruaa/glasmio/scaffold/navigation/IosNavigationMotion.kt), which now lives
 * in LiquidGlassApp.kt. Pure JVM: no Android framework, no Robolectric.
 */
class IosNavigationMotionTest {

    @Test
    fun omegaIsTwoPiOverThreeTenths() {
        // IosNavigationMotion.kt:28
        assertEquals(2.0 * PI / 0.3, IosNavigationOmega, 1e-9)
    }

    @Test
    fun stiffnessIsOmegaSquared() {
        // IosNavigationMotion.kt:29
        val omega = 2.0 * PI / 0.3
        assertEquals((omega * omega).toFloat(), IosNavigationStiffness, 0f)
        // pin the analytic value too, so a re-typed constant cannot pass
        assertEquals(438.649f, IosNavigationStiffness, 0.01f)
    }

    @Test
    fun floatSpringDurationAtTheVisibilityThresholdIsZero() {
        // visibilityThreshold=1f pitfall regression (IosNavigationMotion.kt:35-40
        // comment + LiquidGlassApp.kt r37 "pixel-domain spring duration"): a
        // displacement of exactly 1 (0f -> 1f) already sits inside the
        // visibility threshold, so the stock FloatSpringSpec reports a
        // zero-length duration. This is why the transition clock samples
        // getDurationNanos(0f, screenWidthPx, 0f) in the pixel domain.
        assertEquals(0L, IosNavigationFloatSpring.getDurationNanos(0f, 1f, 0f))
    }

    @Test
    fun floatSpringDurationInPixelDomainIsPositiveAndAboutFourHundredFiftyMillis() {
        val durationNanos = IosNavigationFloatSpring.getDurationNanos(0f, 1440f, 0f)
        val millis = durationNanos / 1_000_000.0
        println("measured spring duration for a 1440px push: " + millis + " ms")
        assertTrue("pixel-domain duration must be positive, got " + durationNanos, durationNanos > 0L)
        assertTrue(
            "expected the r37 measured ~444-460ms band for 1440px, got " + millis + " ms",
            millis in 440.0..465.0
        )
    }

    @Test
    fun floatSpringDurationIsMonotonicInDistance() {
        var previousMillis = -1.0
        for (distance in listOf(2f, 10f, 100f, 500f, 1000f, 1440f, 2400f)) {
            val millis = IosNavigationFloatSpring.getDurationNanos(0f, distance, 0f) / 1_000_000.0
            if (distance > 1f) {
                assertTrue(
                    "pixel-domain distance " + distance + " must have positive duration, got " + millis,
                    millis > 0.0
                )
            }
            assertTrue(
                "duration must be non-decreasing in distance (" +
                    millis + " ms after " + previousMillis + " ms at " + distance + "px)",
                millis >= previousMillis
            )
            previousMillis = millis
        }
    }

    @Test
    fun springValueHitsItsEndpoints() {
        // t=0 starts exactly at the initial value (negative time clamps to the
        // start, LiquidGlassApp.kt getValueFromNanos).
        assertEquals(0f, IosNavigationFloatSpring.getValueFromNanos(0L, 0f, 1f, 0f), 1e-6f)
        assertEquals(0f, IosNavigationFloatSpring.getValueFromNanos(-5L, 0f, 1f, 0f), 1e-6f)
        // a critical spring settles on the target
        assertEquals(1f, IosNavigationFloatSpring.getValueFromNanos(2_000_000_000L, 0f, 1f, 0f), 1e-3f)
    }

    @Test
    fun springValueIsMonotonicTowardsTheTargetWithoutOvershoot() {
        var previous = -2f
        var timeNanos = 0L
        while (timeNanos <= 600_000_000L) {
            val value = IosNavigationFloatSpring.getValueFromNanos(timeNanos, 0f, 1f, 0f)
            assertTrue("spring position must not regress at t=" + timeNanos, value >= previous - 1e-6f)
            assertTrue("critically damped spring must not overshoot the target", value <= 1f + 1e-6f)
            previous = value
            timeNanos += 5_000_000L
        }
    }

    @Test
    fun springVelocityAtStartIsTheInitialVelocity() {
        assertEquals(0f, IosNavigationFloatSpring.getVelocityFromNanos(0L, 0f, 1f, 0f), 1e-6f)
        assertEquals(3f, IosNavigationFloatSpring.getVelocityFromNanos(0L, 0f, 1f, 3f), 1e-6f)
    }

    @Test
    fun springEndVelocityIsAlwaysZero() {
        // getEndVelocity contract: the animation always lands at rest.
        assertEquals(0f, IosNavigationFloatSpring.getEndVelocity(0f, 1f, 0f), 0f)
        assertEquals(0f, IosNavigationFloatSpring.getEndVelocity(5f, -2f, 7f), 0f)
    }

    @Test
    fun navigationPositionEndpointsAreZeroAndOne() {
        val duration = IosNavigationFloatSpring.getDurationNanos(0f, 1440f, 0f)
        // f(0) = 0 exactly; f(1) ~ 1 (the unnormalized critical spring is cut at
        // the real transition clock, IosNavigationMotion.kt:66-72).
        assertEquals(0f, iosNavigationPosition(0f, duration), 1e-6f)
        assertEquals(1f, iosNavigationPosition(1f, duration), 5e-3f)
    }

    @Test
    fun navigationPositionIsMonotonicNonDecreasingOnItsDomain() {
        val duration = 450_000_000L
        var previous = -1f
        var fraction = 0f
        while (fraction <= 1.0001f) {
            val position = iosNavigationPosition(fraction, duration)
            assertTrue("position must not regress at fraction " + fraction, position >= previous - 1e-6f)
            assertTrue("position must stay within [0, 1]", position in -1e-6f..(1f + 1e-6f))
            previous = position
            fraction += 0.01f
        }
    }

    @Test
    fun navigationPositionClampsFractionAndDegenerateDuration() {
        val duration = 450_000_000L
        assertEquals(0f, iosNavigationPosition(-0.5f, duration), 1e-6f)
        // past-1 fractions clamp onto f(1)
        assertEquals(iosNavigationPosition(1f, duration), iosNavigationPosition(1.5f, duration), 0f)
        // degenerate duration: the clamped fraction passes through linearly
        assertEquals(0.25f, iosNavigationPosition(0.25f, 0L), 1e-6f)
        assertEquals(1f, iosNavigationPosition(2f, -1L), 1e-6f)
    }

    @Test
    fun parallaxOffsetIsThirtyPercentOnTheDpGrid() {
        // IosNavigationMotion.kt:86-87: covered travel = round(widthPx/density *
        // 0.7) dp mapped back to pixels; 1440px @ density 3 -> 336dp = 1008px
        // covered, 432px = 0.3W travels.
        assertEquals(432, iosParallaxOffset(1440, 3f))
        // the rounding error stays inside half a dp plus the outer roundToInt
        for (width in listOf(720, 1080, 1081, 1440, 2400)) {
            for (density in listOf(1f, 2.75f, 3f, 3.5f)) {
                val offset = iosParallaxOffset(width, density)
                val ideal = width * 0.3f
                assertTrue(
                    "parallax offset " + offset + " vs ideal " + ideal +
                        " at width " + width + " density " + density,
                    abs(offset - ideal) <= 0.5f * density + 0.5f
                )
            }
        }
    }

    @Test
    fun parallaxOffsetIsNeutralAndScalingAtEdges() {
        assertEquals(0, iosParallaxOffset(0, 3f))
        // never negative across the pixel range
        for (width in 0..1440 step 37) {
            assertTrue("parallax offset must be non-negative at width " + width, iosParallaxOffset(width, 2.75f) >= 0)
        }
        // doubling the width doubles the covered travel (dp-grid rounding aside)
        assertEquals(2 * iosParallaxOffset(720, 3f), iosParallaxOffset(1440, 3f))
        assertTrue(
            "doubling the width must double the covered travel (dp-grid rounding aside)",
            abs(2 * iosParallaxOffset(1080, 2.75f) - iosParallaxOffset(2160, 2.75f)) <= 1
        )
    }
}
