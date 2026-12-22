package io.github.liuran001.mmliquidglass

import android.content.Context
import android.content.SharedPreferences

/**
 * The one tunable the bar exposes, read from the host app's own SharedPreferences.
 *
 * <p>Nothing in the module writes this file — there is no settings UI — but it
 * lets the float height be changed without a rebuild, which is the only value
 * that is really a matter of taste. Each host keeps its own copy, since the
 * file is read through that app's context and lands in that app's data dir.
 */
class GlassConfig private constructor() {

    companion object {

        /** Named before QQ was a target; kept so existing WeChat setups still read. */
        private const val PREFS = "wx_liquid_glass_cfg"

        /** Distance between the bottom of the glass pill and the screen edge, dp. */
        @Volatile
        @JvmField
        var barOffsetDp: Int = 12

        @JvmStatic
        fun load(ctx: Context) {
            try {
                val p = ctx.getSharedPreferences(PREFS, 0)
                barOffsetDp = p.getInt("barOffsetDp", barOffsetDp)
            } catch (t: Throwable) {
                LiquidGlassModule.logErr("config load failed", t)
            }
        }
    }
}
