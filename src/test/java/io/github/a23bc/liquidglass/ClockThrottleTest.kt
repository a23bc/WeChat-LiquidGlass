package io.github.a23bc.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * r38 item 1 group B: ClockThrottle's pure timing decision (the wait
 * computation extracted verbatim from request()). The Handler / Looper /
 * SystemClock plumbing around it cannot run on the JVM (framework singletons,
 * no injected clock/scheduler), so the scheduling itself is recorded as
 * skipped in the round report -- see ClockThrottle.kt's class doc.
 */
class ClockThrottleTest {

    @Test
    fun waitCountsDownTheRemainingInterval() {
        // last run 1000ms ago-ish, interval 400ms, now 1150ms -> 250ms left
        assertEquals(250L, throttleWaitMs(1000L, 400L, 1150L))
    }

    @Test
    fun waitIsZeroOnceTheIntervalHasPassed() {
        assertEquals(0L, throttleWaitMs(1000L, 400L, 1400L)) // exactly due
        assertEquals(0L, throttleWaitMs(1000L, 400L, 5000L)) // long overdue: run straight away
    }

    @Test
    fun waitIsFullIntervalMinusUptimeBeforeTheFirstRun() {
        // mLastRunMs starts at 0: the first request waits the whole interval
        // minus however much uptime has already elapsed.
        assertEquals(400L, throttleWaitMs(0L, 400L, 0L))
        assertEquals(300L, throttleWaitMs(0L, 400L, 100L))
        assertEquals(0L, throttleWaitMs(0L, 400L, 400L))
    }

    @Test
    fun waitNeverGoesNegative() {
        // SystemClock.uptimeMillis is monotonic on device; the max(0L, ...)
        // clamp (kept verbatim in throttleWaitMs) is the belt-and-braces floor
        // for any now beyond lastRun + interval.
        assertEquals(0L, throttleWaitMs(1000L, 400L, 2000L))
        assertEquals(0L, throttleWaitMs(0L, 0L, 0L))
    }
}
