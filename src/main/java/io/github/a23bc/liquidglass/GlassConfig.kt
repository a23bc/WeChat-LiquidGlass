package io.github.a23bc.liquidglass

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import io.github.neoruaa.glasmio.core.normalizeGlassDiffusion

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

        /**
         * Normalized Clear-to-Tinted diffusion amount (0f..1f, 0.5f = native
         * default), mirrored from the standalone control surface through
         * [SettingsProvider]. The hook reads it on resume and feeds it to
         * [GlasmioOverlayState.glassDiffusion], which the theme hands to the
         * library as GlassAppearance.glassDiffusion.
         */
        @Volatile
        @JvmField
        var glassDiffusion: Float = 0.5f

        @JvmStatic
        fun load(ctx: Context) {
            try {
                val p = ctx.getSharedPreferences(PREFS, 0)
                barOffsetDp = p.getInt("barOffsetDp", barOffsetDp)
                val cursor = ctx.contentResolver.query(
                        Uri.parse("content://" + SettingsProvider.AUTHORITY + "/diffusion"),
                        arrayOf("value"), null, null, null)
                cursor?.use {
                    val idx = it.getColumnIndex("value")
                    if (it.moveToFirst() && idx >= 0) {
                        glassDiffusion = normalizeGlassDiffusion(it.getFloat(idx))
                    }
                }
            } catch (t: Throwable) {
                LiquidGlassModule.logErr("config load failed", t)
            }
        }
    }
}
