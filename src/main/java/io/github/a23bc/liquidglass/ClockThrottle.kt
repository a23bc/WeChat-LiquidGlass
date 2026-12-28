package io.github.a23bc.liquidglass

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.max

/**
 * Runs an action at most once per interval, however often it is asked for.
 *
 * <p>Built for upkeep that used to count frames. Once the glass stopped
 * redrawing a still screen, "every N frames" came to mean "never, once things
 * settle" — and settling is exactly when the host has just finished undoing
 * our work. Asking here from the per-frame path gives a run as soon as the
 * interval allows, and one more after the frames stop, but never a run of its
 * own while nothing is asking.
 *
 * <p>Always runs posted, never inline: the actions change layout and must not
 * run inside the pre-draw pass that asks for them. UI thread only.
 */
class ClockThrottle(intervalMs: Long, action: Runnable) {

    private val mHandler = Handler(Looper.getMainLooper())
    private val mIntervalMs = intervalMs
    private val mAction = action
    private val mRun = Runnable { run() }
    private var mLastRunMs: Long = 0
    private var mPending = false

    /** Schedules a run: straight away if the interval has passed, else when it does. */
    fun request() {
        if (mPending) {
            return
        }
        mPending = true
        // r38: the wait computation moved verbatim into throttleWaitMs() below
        // (pure, unit-testable); the Handler scheduling around it is unchanged.
        val wait = throttleWaitMs(mLastRunMs, mIntervalMs, SystemClock.uptimeMillis())
        mHandler.postDelayed(mRun, wait)
    }

    /** Drops a pending run; the next request starts afresh. */
    fun cancel() {
        mHandler.removeCallbacks(mRun)
        mPending = false
    }

    private fun run() {
        mPending = false
        mLastRunMs = SystemClock.uptimeMillis()
        mAction.run()
    }
}

/** Pure timing decision extracted from request(): milliseconds until the next
 *  allowed run, clamped at zero (SystemClock.uptimeMillis is monotonic ms on
 *  device; the clamp mirrors the original max(0L, ...) exactly). */
internal fun throttleWaitMs(lastRunMs: Long, intervalMs: Long, nowMs: Long): Long =
    max(0L, lastRunMs + intervalMs - nowMs)
